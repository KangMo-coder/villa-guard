package com.villaguard.event;

import static com.villaguard.support.ResidentEventFixture.BASE;
import static com.villaguard.support.ResidentEventFixture.OPERATOR;
import static com.villaguard.support.ResidentEventFixture.UNIT_A;
import static com.villaguard.support.ResidentEventFixture.UNIT_B;
import static com.villaguard.support.ResidentEventFixture.UNIT_C;
import static com.villaguard.support.ResidentEventFixture.USER_A1;
import static com.villaguard.support.ResidentEventFixture.USER_A2;
import static com.villaguard.support.ResidentEventFixture.USER_B;
import static com.villaguard.support.ResidentEventFixture.USER_C;
import static com.villaguard.support.ResidentEventFixture.ZONE_A;
import static com.villaguard.support.ResidentEventFixture.ZONE_AB;
import static com.villaguard.support.ResidentEventFixture.ZONE_C;
import static com.villaguard.support.ResidentEventFixture.ZONE_COMMON;
import static com.villaguard.support.ResidentEventFixture.ZONE_COMMON_BAD;
import static com.villaguard.support.ResidentEventFixture.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.dto.EventDetail;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MutableClock;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.support.ResidentEventFixture;
import com.villaguard.user.Role;
import com.villaguard.user.UnitRef;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * GET /api/events/{event_id} 상세 (U04·A07·A08, BE-10). 데이터는 {@link ResidentEventFixture}이며 각 테스트는 롤백된다.
 *
 * <pre>
 * 01: zone-t-a(301호)   02: zone-t-ab(301·302호)   03: zone-t-c(303호)
 * 04: zone-t-common(공용)   05: zone-t-common-bad(공용인데 301호 매핑이 잘못 들어감)
 * </pre>
 * 시계는 고정({@link MutableClock})이라 열람 시각을 정확한 값으로 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
// 테스트가 모두 @Nested 클래스라 중첩 @TestConfiguration이 자동으로 잡히지 않아 명시적으로 가져온다
@Import(EventDetailServiceDbTest.FixedClock.class)
class EventDetailServiceDbTest extends MySqlTestSupport {

	private static final AuthUser A1 = new AuthUser(USER_A1, Role.RESIDENT, UNIT_A);

	private static final AuthUser A2 = new AuthUser(USER_A2, Role.RESIDENT, UNIT_A);

	private static final AuthUser B = new AuthUser(USER_B, Role.RESIDENT, UNIT_B);

	private static final AuthUser C = new AuthUser(USER_C, Role.RESIDENT, UNIT_C);

	private static final AuthUser OP = new AuthUser(OPERATOR, Role.OPERATOR, null);

	/** 소수점 아래가 있는 시각: 열람 시각은 초 단위로 잘라 저장하는지 확인한다 (DATETIME에 넣으면 반올림됨) */
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 12, 15, 40, 30, 789_000_000);

	private static final LocalDateTime NOW_SECONDS = NOW.truncatedTo(ChronoUnit.SECONDS);

	@TestConfiguration
	static class FixedClock {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(NOW);
		}

	}

	@Autowired
	private EventDetailService service;

	@Autowired
	private MutableClock clock;

	@PersistenceContext
	private EntityManager entityManager;

	@Autowired
	private JdbcTemplate jdbc;

	private ResidentEventFixture fx;

	@BeforeEach
	void setUp() {
		this.clock.set(NOW);
		this.fx = new ResidentEventFixture(this.jdbc).base();
		this.fx.event(id("01"), ZONE_A, BASE);
		this.fx.event(id("02"), ZONE_AB, BASE.minusMinutes(10));
		this.fx.event(id("03"), ZONE_C, BASE.minusMinutes(20));
		this.fx.event(id("04"), ZONE_COMMON, BASE.minusMinutes(30));
		this.fx.event(id("05"), ZONE_COMMON_BAD, BASE.minusMinutes(40));
	}

	private static OffsetDateTime kst(LocalDateTime time) {
		return time.atOffset(ZoneOffset.ofHours(9));
	}

	private int viewCount(String eventId) {
		return this.jdbc.queryForObject("SELECT COUNT(*) FROM event_view WHERE event_id = ?", Integer.class, eventId);
	}

	private void expectForbiddenWithoutView(AuthUser viewer, String eventId) {
		assertThatThrownBy(() -> this.service.get(eventId, viewer)).isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.FORBIDDEN);
		assertThat(viewCount(eventId)).isZero();
	}

	@Nested
	@DisplayName("권한")
	class Access {

		@Test
		@DisplayName("주민: 우리 세대 영역 이벤트는 볼 수 있다 (여러 세대 영역이면 두 세대 모두)")
		void ownUnit() {
			assertThat(service.get(id("01"), A1).eventId()).isEqualTo(id("01"));
			assertThat(service.get(id("02"), A1).eventId()).isEqualTo(id("02"));
			assertThat(service.get(id("02"), B).eventId()).isEqualTo(id("02"));
		}

		@Test
		@DisplayName("주민: 다른 세대 영역은 403이고 열람 기록도 남기지 않는다")
		void otherUnit() {
			expectForbiddenWithoutView(C, id("01"));
			expectForbiddenWithoutView(A1, id("03"));
		}

		@Test
		@DisplayName("주민: 공용 영역은 403. 매핑이 잘못 들어간 공용 영역도 403 (D-04)")
		void commonZone() {
			expectForbiddenWithoutView(A1, id("04"));
			expectForbiddenWithoutView(A1, id("05"));
		}

		@Test
		@DisplayName("세대가 없는 주민은 403")
		void residentWithoutUnit() {
			expectForbiddenWithoutView(new AuthUser(USER_A1, Role.RESIDENT, null), id("01"));
		}

		@Test
		@DisplayName("운영자: 공용 영역을 포함해 모두 볼 수 있다. 공용 영역 units는 빈 배열")
		void operatorSeesAll() {
			EventDetail common = service.get(id("04"), OP);
			assertThat(common.zoneType()).isEqualTo(ZoneType.COMMON);
			assertThat(common.units()).isEmpty();
			assertThat(service.get(id("03"), OP).units()).containsExactly(new UnitRef(UNIT_C, "303호"));
		}

		@Test
		@DisplayName("없는 이벤트는 404")
		void notFound() {
			assertThatThrownBy(() -> service.get("f0000000-0000-4000-8000-999999999999", OP))
				.isInstanceOf(ApiException.class)
				.extracting((e) -> ((ApiException) e).getErrorCode())
				.isEqualTo(ErrorCode.NOT_FOUND);
		}

	}

	@Nested
	@DisplayName("역할별 값")
	class RoleValues {

		@Test
		@DisplayName("주민: confidence·model_version·operator_checked_at·reporter_user_id·verdict.operator_id는 null (D-05)")
		void residentHidesOperatorFields() {
			jdbc.update("UPDATE event SET operator_checked_at = ?, operator_checked_by = 1 WHERE id = ?",
					BASE.plusMinutes(5), id("02"));
			fx.report(id("02"), USER_B, "REVIEWED");
			fx.verdict(id("02"), "FALSE_POSITIVE");

			EventDetail d = service.get(id("02"), A1);
			assertThat(d.confidence()).isNull();
			assertThat(d.modelVersion()).isNull();
			assertThat(d.operatorCheckedAt()).isNull();
			assertThat(d.report().reporterUserId()).isNull();
			assertThat(d.verdict().operatorId()).isNull();
			// 판정 근거는 신고한 이벤트면 주민에게도 보인다 (화면 정의서 v0.6)
			assertThat(d.verdict().note()).isEqualTo("근거");
			assertThat(d.repeatAnalysis()).isNull();
		}

		@Test
		@DisplayName("운영자: 운영자 전용 값을 채운다. confidence 끝의 0은 뺀다")
		void operatorSeesOperatorFields() {
			jdbc.update("UPDATE event SET operator_checked_at = ?, operator_checked_by = 1 WHERE id = ?",
					BASE.plusMinutes(5), id("02"));
			fx.report(id("02"), USER_B, "REVIEWED");
			fx.verdict(id("02"), "FALSE_POSITIVE");

			EventDetail d = service.get(id("02"), OP);
			assertThat(d.confidence()).isEqualByComparingTo(new BigDecimal("0.9"));
			assertThat(d.confidence().toPlainString()).isEqualTo("0.9");
			assertThat(d.modelVersion()).isEqualTo("test");
			assertThat(d.operatorCheckedAt()).isEqualTo(kst(BASE.plusMinutes(5)));
			assertThat(d.report().reporterUserId()).isEqualTo(USER_B);
			assertThat(d.verdict().operatorId()).isEqualTo(OPERATOR);
		}

		@Test
		@DisplayName("기본 칸: 영역·세대·시각 (+09:00)")
		void basicFields() {
			EventDetail d = service.get(id("02"), A1);
			assertThat(d.cameraId()).isEqualTo("cam-t1");
			assertThat(d.zoneId()).isEqualTo(ZONE_AB);
			assertThat(d.zoneName()).isEqualTo("301·302호 복도");
			assertThat(d.zoneType()).isEqualTo(ZoneType.PRIVATE);
			assertThat(d.units()).containsExactly(new UnitRef(UNIT_A, "301호"), new UnitRef(UNIT_B, "302호"));
			assertThat(d.level()).isEqualTo(EventLevel.SUSPECT);
			assertThat(d.action()).isEqualTo(EventAction.INTRUSION_ATTEMPT);
			assertThat(d.status()).isEqualTo(EventStatus.OPEN);
			assertThat(d.startedAt()).isEqualTo(kst(BASE.minusMinutes(10)));
			assertThat(d.endedAt()).isNull();
			assertThat(d.receivedAt()).isNotNull();
		}

	}

	@Nested
	@DisplayName("응답·신고·판정 상태 (U03과 같은 기준)")
	class Status {

		@Test
		@DisplayName("응답 전: 미확인, 잠기지 않음")
		void noResponse() {
			EventDetail d = service.get(id("01"), A1);
			assertThat(d.confirmed()).isFalse();
			assertThat(d.currentResponse()).isNull();
			assertThat(d.responseLocked()).isFalse();
			assertThat(d.reportStatus()).isNull();
			assertThat(d.report()).isNull();
			assertThat(d.verdict()).isNull();
		}

		@Test
		@DisplayName("주민 확인 완료는 세대 기준: 같은 세대 다른 사용자의 최신 응답이 보인다 (D-09)")
		void sameUnitLatest() {
			fx.response(id("01"), USER_A1, "UNSURE");
			fx.response(id("01"), USER_A2, "SUSPICIOUS");

			EventDetail d = service.get(id("01"), A1);
			assertThat(d.confirmed()).isTrue();
			assertThat(d.currentResponse().response()).isEqualTo(ResponseType.SUSPICIOUS);
			assertThat(d.currentResponse().userId()).isEqualTo(USER_A2);
		}

		@Test
		@DisplayName("여러 세대 영역: 다른 세대의 응답은 우리 세대 확인이 아니다. 운영자는 이벤트 기준으로 본다")
		void otherUnitResponse() {
			fx.response(id("02"), USER_B, "SUSPICIOUS");

			EventDetail mine = service.get(id("02"), A1);
			assertThat(mine.confirmed()).isFalse();
			assertThat(mine.currentResponse()).isNull();

			EventDetail op = service.get(id("02"), OP);
			assertThat(op.confirmed()).isTrue();
			assertThat(op.currentResponse().userId()).isEqualTo(USER_B);
		}

		@Test
		@DisplayName("다른 세대가 신고하면 우리 세대도 잠기고 신고 내용이 보인다 (이벤트 단위, D-07). 판정은 신고가 있으니 보인다")
		void otherUnitReport() {
			fx.report(id("02"), USER_B, "REVIEWED");
			fx.verdict(id("02"), "FALSE_POSITIVE");

			EventDetail d = service.get(id("02"), A2);
			assertThat(d.confirmed()).isFalse();
			assertThat(d.responseLocked()).isTrue();
			assertThat(d.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
			assertThat(d.report().reason()).isEqualTo(ReportReason.OTHER);
			assertThat(d.verdict().verdict()).isEqualTo(VerdictType.FALSE_POSITIVE);
		}

		@Test
		@DisplayName("신고 없는 이벤트를 판정: 주민에게는 판정 null, 운영자에게는 보인다 (D-06)")
		void verdictWithoutReport() {
			fx.response(id("01"), USER_A1, "SUSPICIOUS");
			fx.verdict(id("01"), "TRUE_POSITIVE");

			assertThat(service.get(id("01"), A1).verdict()).isNull();
			assertThat(service.get(id("01"), OP).verdict().verdict()).isEqualTo(VerdictType.TRUE_POSITIVE);
		}

	}

	@Nested
	@DisplayName("열람 기록 (D-08)")
	class View {

		@Test
		@DisplayName("처음 열면 처음·마지막 열람 시각이 지금(초 단위로 자름)이고, 응답(확인 상태)은 바뀌지 않는다")
		void firstView() {
			EventDetail d = service.get(id("01"), A1);

			assertThat(d.myView().firstViewedAt()).isEqualTo(kst(NOW_SECONDS));
			assertThat(d.myView().lastViewedAt()).isEqualTo(kst(NOW_SECONDS));
			assertThat(jdbc.queryForObject("SELECT first_viewed_at FROM event_view WHERE event_id = ? AND user_id = ?",
					LocalDateTime.class, id("01"), USER_A1))
				.isEqualTo(NOW_SECONDS);
			assertThat(d.confirmed()).isFalse();
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_response WHERE event_id = ?", Integer.class,
					id("01")))
				.isZero();
			assertThat(viewCount(id("01"))).isEqualTo(1);
		}

		@Test
		@DisplayName("다시 열면 처음 시각은 그대로, 마지막 시각만 갱신 (행은 1개)")
		void revisit() {
			fx.view(id("01"), USER_A1);

			EventDetail d = service.get(id("01"), A1);
			assertThat(d.myView().firstViewedAt()).isEqualTo(kst(BASE));
			assertThat(d.myView().lastViewedAt()).isEqualTo(kst(NOW_SECONDS));
			assertThat(viewCount(id("01"))).isEqualTo(1);

			clock.advance(Duration.ofMinutes(3));
			// 실제로는 요청마다 트랜잭션이 따로라 JPA 1차 캐시가 남지 않는다. 이 테스트는 한 트랜잭션이라 비워서 다음 요청처럼 만든다
			entityManager.clear();
			EventDetail again = service.get(id("01"), A1);
			assertThat(again.myView().firstViewedAt()).isEqualTo(kst(BASE));
			assertThat(again.myView().lastViewedAt()).isEqualTo(kst(NOW_SECONDS.plusMinutes(3)));
			assertThat(viewCount(id("01"))).isEqualTo(1);
		}

		@Test
		@DisplayName("마지막 열람 시각이 앞으로 가 있어도 뒤로 돌리지 않는다 (ck_event_view_order)")
		void neverMovesBack() {
			LocalDateTime future = NOW_SECONDS.plusDays(1);
			jdbc.update("INSERT INTO event_view (event_id, user_id, first_viewed_at, last_viewed_at) "
					+ "VALUES (?, ?, ?, ?)", id("01"), USER_A1, future, future);

			EventDetail d = service.get(id("01"), A1);
			assertThat(d.myView().lastViewedAt()).isEqualTo(kst(future));
		}

		@Test
		@DisplayName("열람은 사용자별: 같은 세대 다른 사용자, 운영자는 각자 기록")
		void perUser() {
			service.get(id("01"), A1);
			service.get(id("01"), A2);
			service.get(id("01"), OP);
			assertThat(viewCount(id("01"))).isEqualTo(3);
		}

	}

	@Nested
	@DisplayName("클립 (BE-9 ClipUrlIssuer)")
	class Clip {

		@Test
		@DisplayName("업로드 전: PREPARING, URL 없음")
		void preparing() {
			EventDetail d = service.get(id("01"), A1);
			assertThat(d.clipStatus()).isEqualTo(ClipStatus.PREPARING);
			assertThat(d.clipUrl()).isNull();
			assertThat(d.clipUrlExpiresAt()).isNull();
		}

		@Test
		@DisplayName("READY: 서명된 로컬 재생 URL과 만료 시각, 저장 경로(clip_key)는 노출하지 않음")
		void ready() {
			jdbc.update("UPDATE event SET clip_key = ?, clip_started_at = ?, clip_ended_at = ?, clip_size_bytes = 100, "
					+ "clip_uploaded_at = ? WHERE id = ?", "clips/" + id("01") + ".mp4", BASE.minusSeconds(5),
					BASE.plusSeconds(30), BASE.plusMinutes(1), id("01"));

			EventDetail d = service.get(id("01"), A1);
			assertThat(d.clipStatus()).isEqualTo(ClipStatus.READY);
			assertThat(d.clipUrl()).startsWith("http://localhost:8080/api/clips/" + id("01") + "?expires=")
				.contains("signature=")
				.doesNotContain("clips/" + id("01") + ".mp4");
			assertThat(d.clipUrlExpiresAt()).isAfter(kst(NOW));
		}

		@Test
		@DisplayName("30일 보관 후 삭제: EXPIRED, URL 없음")
		void expired() {
			jdbc.update("UPDATE event SET clip_key = 'clips/x.mp4', clip_uploaded_at = ?, clip_deleted_at = ? "
					+ "WHERE id = ?", BASE, BASE.plusDays(30), id("01"));

			EventDetail d = service.get(id("01"), OP);
			assertThat(d.clipStatus()).isEqualTo(ClipStatus.EXPIRED);
			assertThat(d.clipUrl()).isNull();
		}

	}

}
