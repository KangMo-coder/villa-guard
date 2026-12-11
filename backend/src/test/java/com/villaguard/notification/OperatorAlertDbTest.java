package com.villaguard.notification;

import static com.villaguard.support.ResidentEventFixture.BASE;
import static com.villaguard.support.ResidentEventFixture.UNIT_A;
import static com.villaguard.support.ResidentEventFixture.UNIT_B;
import static com.villaguard.support.ResidentEventFixture.USER_A1;
import static com.villaguard.support.ResidentEventFixture.USER_A2;
import static com.villaguard.support.ResidentEventFixture.USER_B;
import static com.villaguard.support.ResidentEventFixture.ZONE_A;
import static com.villaguard.support.ResidentEventFixture.ZONE_AB;
import static com.villaguard.support.ResidentEventFixture.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.Event;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventRepository;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ResponseType;
import com.villaguard.resident.EventResponseService;
import com.villaguard.resident.ReportRequest;
import com.villaguard.resident.ResponseRequest;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.support.ResidentEventFixture;
import com.villaguard.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자 실제 의심 응답 알림 작업 생성 (BE-16, tables.md 3.13 OPERATOR_SUSPICIOUS). 운영자 수신처 설정을 켠 상태.
 * OperatorAlertService를 직접 부르는 경우와 응답 저장(EventResponseService.respond)을 거치는 흐름을 확인한다.
 * 동시 응답은 OperatorAlertConcurrencyDbTest. 각 테스트는 롤백된다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
@TestPropertySource(properties = "app.telegram.operator-chat-id=" + OperatorAlertDbTest.OPERATOR_CHAT)
class OperatorAlertDbTest extends MySqlTestSupport {

	/** 테스트용 운영자 수신처 (실제 값 아님) */
	static final long OPERATOR_CHAT = -100900000001L;

	@Autowired
	private OperatorAlertService service;

	@Autowired
	private NotificationRepository notificationRepository;

	@Autowired
	private EventRepository eventRepository;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private EventResponseService responseService;

	@BeforeEach
	void setUp() {
		new ResidentEventFixture(this.jdbc).base()
			.event(id("01"), ZONE_A, BASE)
			.event(id("02"), ZONE_A, BASE.plusMinutes(2))
			.event(id("03"), ZONE_AB, BASE.minusMinutes(10));
	}

	private Event event(String eventId) {
		return this.eventRepository.findById(eventId).orElseThrow();
	}

	private List<Map<String, Object>> operatorRows(String eventId) {
		return this.jdbc.queryForList("""
				SELECT type, level, recipient_user_id, chat_id, status, attempt_count, dedup_key
				FROM notification WHERE event_id = ? AND type = 'OPERATOR_SUSPICIOUS'""", eventId);
	}

	@Test
	@DisplayName("'실제 의심' 응답이면 운영자 알림 작업 1건: 수신 사용자·등급 없음, 설정 chat_id, PENDING, dedup_key OPERATOR_SUSPICIOUS:<event_id>")
	void suspiciousCreatesOne() {
		boolean created = this.service.onResponseSaved(event(id("01")), ResponseType.SUSPICIOUS);

		assertThat(created).isTrue();
		assertThat(operatorRows(id("01"))).singleElement()
			.satisfies((row) -> assertThat(row).containsEntry("type", "OPERATOR_SUSPICIOUS")
				.containsEntry("level", null)
				.containsEntry("recipient_user_id", null)
				.containsEntry("chat_id", OPERATOR_CHAT)
				.containsEntry("status", "PENDING")
				.containsEntry("attempt_count", 0)
				.containsEntry("dedup_key", "OPERATOR_SUSPICIOUS:" + id("01")));
	}

	@Test
	@DisplayName("같은 이벤트에 '실제 의심'이 다시 와도 운영자 알림은 1건 (이벤트당 1회, 예외 없이 건너뜀)")
	void secondSuspiciousIsSkipped() {
		Event event = event(id("01"));

		assertThat(this.service.onResponseSaved(event, ResponseType.SUSPICIOUS)).isTrue();
		assertThat(this.service.onResponseSaved(event, ResponseType.SUSPICIOUS)).isFalse();

		assertThat(operatorRows(id("01"))).hasSize(1);
	}

	@Test
	@DisplayName("'잘 모르겠어요'·'정상이에요' 응답은 운영자 알림을 만들지 않는다")
	void otherResponsesCreateNothing() {
		Event event = event(id("01"));

		assertThat(this.service.onResponseSaved(event, ResponseType.UNSURE)).isFalse();
		assertThat(this.service.onResponseSaved(event, ResponseType.NORMAL)).isFalse();

		assertThat(operatorRows(id("01"))).isEmpty();
	}

	@Test
	@DisplayName("이벤트가 다르면 각각 1건씩 만든다")
	void onePerEvent() {
		this.service.onResponseSaved(event(id("01")), ResponseType.SUSPICIOUS);
		this.service.onResponseSaved(event(id("02")), ResponseType.SUSPICIOUS);

		assertThat(operatorRows(id("01"))).hasSize(1);
		assertThat(operatorRows(id("02"))).hasSize(1);
	}

	@Test
	@DisplayName("운영자 알림 행은 주민 알림 5분 재발송 제한 비교에 들어가지 않는다")
	void notCountedForResidentResendLimit() {
		this.service.onResponseSaved(event(id("01")), ResponseType.SUSPICIOUS);

		// 2분 뒤 같은 영역·같은 등급 이벤트(02)의 5분 비교: 01에는 운영자 알림만 있으므로 막지 않는다
		assertThat(this.notificationRepository.existsNotifiedEventBetween(ZONE_A, EventLevel.SUSPECT,
				BASE.minusMinutes(3), BASE.plusMinutes(7), id("02")))
			.isFalse();
	}

	@Nested
	@DisplayName("응답 저장(EventResponseService.respond)을 거칠 때")
	class ThroughResponse {

		private static final AuthUser A1 = new AuthUser(USER_A1, Role.RESIDENT, UNIT_A);

		private static final AuthUser A2 = new AuthUser(USER_A2, Role.RESIDENT, UNIT_A);

		private static final AuthUser B = new AuthUser(USER_B, Role.RESIDENT, UNIT_B);

		private void respond(String eventId, AuthUser resident, ResponseType response) {
			OperatorAlertDbTest.this.responseService.respond(eventId, resident, new ResponseRequest(response));
		}

		private int responses(String eventId, String response) {
			return OperatorAlertDbTest.this.jdbc.queryForObject(
					"SELECT COUNT(*) FROM user_response WHERE event_id = ? AND response = ?", Integer.class, eventId,
					response);
		}

		@Test
		@DisplayName("처음 '실제 의심' 응답: 응답이 저장되고 같은 트랜잭션에서 운영자 알림 1건")
		void firstSuspicious() {
			respond(id("01"), A1, ResponseType.SUSPICIOUS);

			assertThat(responses(id("01"), "SUSPICIOUS")).isEqualTo(1);
			assertThat(operatorRows(id("01"))).hasSize(1);
		}

		@Test
		@DisplayName("'잘 모르겠어요' 뒤 '실제 의심'으로 바꾸면 그때 운영자 알림 1건")
		void unsureThenSuspicious() {
			respond(id("01"), A1, ResponseType.UNSURE);
			assertThat(operatorRows(id("01"))).isEmpty();

			respond(id("01"), A1, ResponseType.SUSPICIOUS);

			assertThat(operatorRows(id("01"))).hasSize(1);
		}

		@Test
		@DisplayName("'실제 의심' → '잘 모르겠어요' → '실제 의심'이어도 운영자 알림은 1건이고 응답은 3건 모두 저장")
		void suspiciousUnsureSuspicious() {
			respond(id("01"), A1, ResponseType.SUSPICIOUS);
			respond(id("01"), A1, ResponseType.UNSURE);
			respond(id("01"), A1, ResponseType.SUSPICIOUS);

			assertThat(responses(id("01"), "SUSPICIOUS")).isEqualTo(2);
			assertThat(responses(id("01"), "UNSURE")).isEqualTo(1);
			assertThat(operatorRows(id("01"))).hasSize(1);
		}

		@Test
		@DisplayName("같은 세대 다른 사용자가 이어서 '실제 의심'을 보내도 운영자 알림은 1건")
		void sameUnitOtherUser() {
			respond(id("01"), A1, ResponseType.SUSPICIOUS);
			respond(id("01"), A2, ResponseType.SUSPICIOUS);

			assertThat(responses(id("01"), "SUSPICIOUS")).isEqualTo(2);
			assertThat(operatorRows(id("01"))).hasSize(1);
		}

		@Test
		@DisplayName("여러 세대가 보는 영역에서 다른 세대가 '실제 의심'을 보내도 이벤트당 1건")
		void otherUnit() {
			respond(id("03"), A1, ResponseType.SUSPICIOUS);
			respond(id("03"), B, ResponseType.SUSPICIOUS);

			assertThat(responses(id("03"), "SUSPICIOUS")).isEqualTo(2);
			assertThat(operatorRows(id("03"))).hasSize(1);
		}

		@Test
		@DisplayName("신고 뒤 '실제 의심'은 409 RESPONSE_LOCKED이고 그 응답도 운영자 알림도 남지 않는다")
		void lockedAfterReport() {
			OperatorAlertDbTest.this.responseService.report(id("01"), A1,
					new ReportRequest(ReportReason.VISITOR_DELIVERY, null, false));

			assertThatThrownBy(() -> respond(id("01"), A1, ResponseType.SUSPICIOUS)).isInstanceOf(ApiException.class)
				.extracting((e) -> ((ApiException) e).getErrorCode())
				.isEqualTo(ErrorCode.RESPONSE_LOCKED);
			assertThat(responses(id("01"), "SUSPICIOUS")).isZero();
			assertThat(operatorRows(id("01"))).isEmpty();
		}

		@Test
		@DisplayName("오탐 신고(정상이에요)는 운영자 알림을 만들지 않는다")
		void reportCreatesNothing() {
			OperatorAlertDbTest.this.responseService.report(id("01"), A1,
					new ReportRequest(ReportReason.VISITOR_DELIVERY, null, false));

			assertThat(operatorRows(id("01"))).isEmpty();
		}

	}

}
