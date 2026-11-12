package com.villaguard.resident;

import static com.villaguard.support.ResidentEventFixture.BASE;
import static com.villaguard.support.ResidentEventFixture.OPERATOR;
import static com.villaguard.support.ResidentEventFixture.UNIT_A;
import static com.villaguard.support.ResidentEventFixture.UNIT_B;
import static com.villaguard.support.ResidentEventFixture.USER_A1;
import static com.villaguard.support.ResidentEventFixture.USER_A2;
import static com.villaguard.support.ResidentEventFixture.USER_B;
import static com.villaguard.support.ResidentEventFixture.ZONE_A;
import static com.villaguard.support.ResidentEventFixture.ZONE_AB;
import static com.villaguard.support.ResidentEventFixture.ZONE_C;
import static com.villaguard.support.ResidentEventFixture.ZONE_COMMON;
import static com.villaguard.support.ResidentEventFixture.ZONE_COMMON_BAD;
import static com.villaguard.support.ResidentEventFixture.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UnitEventStatus;
import com.villaguard.event.UnitEventStatusReader;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.support.ResidentEventFixture;
import com.villaguard.user.Role;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * U04 응답·U05 오탐 신고 저장 (BE-10). 데이터는 {@link ResidentEventFixture}이며 각 테스트는 롤백된다.
 * 동시 요청은 EventResponseConcurrencyDbTest.
 *
 * <pre>
 * 01: zone-t-a(301호)   02: zone-t-ab(301·302호)   03: zone-t-c(303호)
 * 04: zone-t-common(공용)   05: zone-t-common-bad(공용인데 301호 매핑이 잘못 들어감)
 * </pre>
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class EventResponseServiceDbTest extends MySqlTestSupport {

	private static final AuthUser A1 = new AuthUser(USER_A1, Role.RESIDENT, UNIT_A);

	private static final AuthUser A2 = new AuthUser(USER_A2, Role.RESIDENT, UNIT_A);

	private static final AuthUser B = new AuthUser(USER_B, Role.RESIDENT, UNIT_B);

	private static final AuthUser OP = new AuthUser(OPERATOR, Role.OPERATOR, null);

	private static final ResponseRequest SUSPICIOUS = new ResponseRequest(ResponseType.SUSPICIOUS);

	private static final ResponseRequest UNSURE = new ResponseRequest(ResponseType.UNSURE);

	private static final ReportRequest REPORT = new ReportRequest(ReportReason.VISITOR_DELIVERY, "택배 기사님이었어요",
			true);

	@Autowired
	private EventResponseService service;

	@Autowired
	private UnitEventStatusReader statusReader;

	@Autowired
	private JdbcTemplate jdbc;

	private ResidentEventFixture fx;

	@BeforeEach
	void setUp() {
		this.fx = new ResidentEventFixture(this.jdbc).base();
		this.fx.event(id("01"), ZONE_A, BASE);
		this.fx.event(id("02"), ZONE_AB, BASE.minusMinutes(10));
		this.fx.event(id("03"), ZONE_C, BASE.minusMinutes(20));
		this.fx.event(id("04"), ZONE_COMMON, BASE.minusMinutes(30));
		this.fx.event(id("05"), ZONE_COMMON_BAD, BASE.minusMinutes(40));
	}

	private static void expectError(ThrowingCallable call, ErrorCode code) {
		assertThatThrownBy(call).isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(code);
	}

	private int count(String table, String eventId) {
		return this.jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE event_id = ?", Integer.class,
				eventId);
	}

	private UnitEventStatus statusOf(long unitId, String eventId) {
		Map<String, UnitEventStatus> statuses = this.statusReader.read(unitId, List.of(eventId));
		return statuses.get(eventId);
	}

	@Nested
	@DisplayName("POST /response")
	class Respond {

		@Test
		@DisplayName("저장하면 확인 완료, 잠기지 않음")
		void save() {
			ResponseResult result = service.respond(id("01"), A1, SUSPICIOUS);

			assertThat(result.eventId()).isEqualTo(id("01"));
			assertThat(result.confirmed()).isTrue();
			assertThat(result.responseLocked()).isFalse();
			assertThat(result.currentResponse().response()).isEqualTo(ResponseType.SUSPICIOUS);
			assertThat(result.currentResponse().userId()).isEqualTo(USER_A1);
			assertThat(result.currentResponse().createdAt()).isNotNull();
			assertThat(statusOf(UNIT_A, id("01")).confirmed()).isTrue();
		}

		@Test
		@DisplayName("바꿀 때마다 이력 1행, 최신 행이 현재 응답 (같은 세대 다른 사용자가 바꿔도 세대의 현재 응답)")
		void history() {
			service.respond(id("01"), A1, SUSPICIOUS);
			service.respond(id("01"), A1, UNSURE);
			service.respond(id("01"), A2, SUSPICIOUS);

			assertThat(count("user_response", id("01"))).isEqualTo(3);
			UnitEventStatus status = statusOf(UNIT_A, id("01"));
			assertThat(status.response()).isEqualTo(ResponseType.SUSPICIOUS);
			assertThat(status.currentResponse().getUser().getId()).isEqualTo(USER_A2);
		}

		@Test
		@DisplayName("NORMAL은 400 (오탐 신고로만), 아무것도 저장하지 않는다")
		void normalRejected() {
			assertThatThrownBy(() -> service.respond(id("01"), A1, new ResponseRequest(ResponseType.NORMAL)))
				.isInstanceOf(ApiException.class)
				.satisfies((e) -> {
					ApiException api = (ApiException) e;
					assertThat(api.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
					assertThat(api.getErrors()).singleElement()
						.satisfies((f) -> assertThat(f.field()).isEqualTo("response"));
				});
			assertThat(count("user_response", id("01"))).isZero();
		}

		@Test
		@DisplayName("다른 세대·공용(매핑이 잘못 들어간 공용 포함)은 403, 없는 이벤트는 404")
		void access() {
			expectError(() -> service.respond(id("03"), A1, SUSPICIOUS), ErrorCode.FORBIDDEN);
			expectError(() -> service.respond(id("04"), A1, SUSPICIOUS), ErrorCode.FORBIDDEN);
			expectError(() -> service.respond(id("05"), A1, SUSPICIOUS), ErrorCode.FORBIDDEN);
			expectError(() -> service.respond("f0000000-0000-4000-8000-999999999999", A1, SUSPICIOUS),
					ErrorCode.NOT_FOUND);
			assertThat(count("user_response", id("03")) + count("user_response", id("04"))
					+ count("user_response", id("05")))
				.isZero();
		}

		@Test
		@DisplayName("운영자·세대 없는 주민은 403 (경로 보안과 별개로 서비스에서도)")
		void notResident() {
			expectError(() -> service.respond(id("01"), OP, SUSPICIOUS), ErrorCode.FORBIDDEN);
			expectError(() -> service.respond(id("01"), new AuthUser(USER_A1, Role.RESIDENT, null), SUSPICIOUS),
					ErrorCode.FORBIDDEN);
		}

		@Test
		@DisplayName("신고 후에는 409 RESPONSE_LOCKED, 응답이 늘지 않는다")
		void lockedAfterReport() {
			service.respond(id("01"), A1, UNSURE);
			service.report(id("01"), A1, REPORT);

			expectError(() -> service.respond(id("01"), A1, SUSPICIOUS), ErrorCode.RESPONSE_LOCKED);
			expectError(() -> service.respond(id("01"), A2, SUSPICIOUS), ErrorCode.RESPONSE_LOCKED);
			assertThat(count("user_response", id("01"))).isEqualTo(2);
			assertThat(statusOf(UNIT_A, id("01")).response()).isEqualTo(ResponseType.NORMAL);
		}

		@Test
		@DisplayName("여러 세대 영역: 다른 세대가 먼저 신고하면 우리 세대도 409 (이벤트 단위 잠금, MVP 한계)")
		void lockedByOtherUnit() {
			service.report(id("02"), B, REPORT);
			expectError(() -> service.respond(id("02"), A1, SUSPICIOUS), ErrorCode.RESPONSE_LOCKED);
		}

	}

	@Nested
	@DisplayName("POST /report")
	class Report {

		@Test
		@DisplayName("NORMAL 응답과 신고를 함께 저장. 신고자는 그 응답의 사용자, 상태 PENDING, 응답 잠금")
		void save() {
			service.respond(id("01"), A1, UNSURE);
			ReportResult result = service.report(id("01"), A1, REPORT);

			assertThat(result.eventId()).isEqualTo(id("01"));
			assertThat(result.confirmed()).isTrue();
			assertThat(result.responseLocked()).isTrue();
			assertThat(result.reportStatus()).isEqualTo(ReportStatus.PENDING);
			assertThat(result.currentResponse().response()).isEqualTo(ResponseType.NORMAL);
			assertThat(result.currentResponse().userId()).isEqualTo(USER_A1);
			assertThat(result.report().reportId()).isPositive();
			assertThat(result.report().reason()).isEqualTo(ReportReason.VISITOR_DELIVERY);
			assertThat(result.report().detail()).isEqualTo("택배 기사님이었어요");
			assertThat(result.report().trainingConsent()).isTrue();
			assertThat(result.report().status()).isEqualTo(ReportStatus.PENDING);
			assertThat(result.report().reporterUserId()).isNull();
			assertThat(result.report().createdAt()).isNotNull();

			// DB: 신고의 response_id가 방금 저장한 NORMAL 응답 (이전 UNSURE는 이력으로 남음)
			Map<String, Object> row = jdbc.queryForMap("SELECT r.response, r.user_id, f.reason, f.detail, "
					+ "f.training_consent, f.status FROM fp_report f JOIN user_response r ON r.id = f.response_id "
					+ "WHERE f.event_id = ?", id("01"));
			assertThat(row).containsEntry("response", "NORMAL")
				.containsEntry("user_id", USER_A1)
				.containsEntry("reason", "VISITOR_DELIVERY")
				.containsEntry("detail", "택배 기사님이었어요")
				.containsEntry("status", "PENDING");
			assertThat(row.get("training_consent")).isIn(true, 1, 1L);
			assertThat(count("user_response", id("01"))).isEqualTo(2);
		}

		@Test
		@DisplayName("응답 없이 바로 신고해도 된다. 추가 설명은 앞뒤 공백을 지우고, 비면 null")
		void detailNormalized() {
			ReportResult blank = service.report(id("01"), A1, new ReportRequest(ReportReason.OTHER, "   ", false));
			assertThat(blank.report().detail()).isNull();
			assertThat(blank.report().trainingConsent()).isFalse();
			assertThat(jdbc.queryForObject("SELECT detail FROM fp_report WHERE event_id = ?", String.class, id("01")))
				.isNull();

			ReportResult trimmed = service.report(id("02"), B,
					new ReportRequest(ReportReason.MAINTENANCE, "  점검 기사님  ", false));
			assertThat(trimmed.report().detail()).isEqualTo("점검 기사님");
		}

		@Test
		@DisplayName("이벤트당 1회: 다시 신고하면 409 REPORT_ALREADY_EXISTS, NORMAL 응답도 늘지 않는다")
		void duplicate() {
			service.report(id("01"), A1, REPORT);
			expectError(() -> service.report(id("01"), A2, REPORT), ErrorCode.REPORT_ALREADY_EXISTS);
			assertThat(count("fp_report", id("01"))).isEqualTo(1);
			assertThat(count("user_response", id("01"))).isEqualTo(1);
		}

		@Test
		@DisplayName("여러 세대 영역: 다른 세대가 먼저 신고했으면 409 (D-07 이벤트당 1건)")
		void otherUnitAlreadyReported() {
			service.report(id("02"), B, REPORT);
			expectError(() -> service.report(id("02"), A1, REPORT), ErrorCode.REPORT_ALREADY_EXISTS);
			// 우리 세대는 응답이 없으므로 미확인 그대로, 응답은 잠김
			UnitEventStatus mine = statusOf(UNIT_A, id("02"));
			assertThat(mine.confirmed()).isFalse();
			assertThat(mine.responseLocked()).isTrue();
		}

		@Test
		@DisplayName("다른 세대·공용은 403, 없는 이벤트는 404, 운영자는 403. 아무것도 저장하지 않는다")
		void access() {
			expectError(() -> service.report(id("03"), A1, REPORT), ErrorCode.FORBIDDEN);
			expectError(() -> service.report(id("04"), A1, REPORT), ErrorCode.FORBIDDEN);
			expectError(() -> service.report(id("05"), A1, REPORT), ErrorCode.FORBIDDEN);
			expectError(() -> service.report(id("01"), OP, REPORT), ErrorCode.FORBIDDEN);
			expectError(() -> service.report("f0000000-0000-4000-8000-999999999999", A1, REPORT),
					ErrorCode.NOT_FOUND);
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fp_report WHERE event_id LIKE 'f0000000-%'",
					Integer.class))
				.isZero();
		}

	}

}
