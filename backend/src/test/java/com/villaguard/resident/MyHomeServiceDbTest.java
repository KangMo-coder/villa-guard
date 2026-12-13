package com.villaguard.resident;

import static com.villaguard.support.ResidentEventFixture.BASE;
import static com.villaguard.support.ResidentEventFixture.OPERATOR;
import static com.villaguard.support.ResidentEventFixture.UNIT_A;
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

import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.VerdictType;
import com.villaguard.resident.MyHomeResponse.LatestReview;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.support.ResidentEventFixture;
import com.villaguard.telegram.TelegramLinkService;
import com.villaguard.telegram.TelegramLinkStatus;
import com.villaguard.user.MeResponse.UnitInfo;
import com.villaguard.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * U02 내 세대 현황의 값 계산. 데이터는 {@link ResidentEventFixture}이며 각 테스트는 롤백된다.
 * 301호 사용자 A1로 조회한다. zone-t-a는 301호만, zone-t-ab는 301·302호가 같이 쓴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class MyHomeServiceDbTest extends MySqlTestSupport {

	private static final AuthUser A1 = new AuthUser(USER_A1, Role.RESIDENT, UNIT_A);

	@Autowired
	private MyHomeService service;

	@Autowired
	private MyEventService eventService;

	@Autowired
	private TelegramLinkService telegramLinkService;

	@Autowired
	private JdbcTemplate jdbc;

	private ResidentEventFixture fx;

	@BeforeEach
	void setUp() {
		this.fx = new ResidentEventFixture(this.jdbc).base();
	}

	private MyHomeResponse home() {
		return this.service.get(A1);
	}

	/** 신고와 판정이 있는 이벤트. 판정 시각을 정해서 넣는다 */
	private void reviewed(String eventId, String zoneId, LocalDateTime startedAt, long reporter, String verdict,
			LocalDateTime reviewedAt) {
		this.fx.event(eventId, zoneId, startedAt).report(eventId, reporter, "REVIEWED").verdict(eventId, verdict);
		reviewedAt(eventId, reviewedAt);
	}

	private void reviewedAt(String eventId, LocalDateTime reviewedAt) {
		this.jdbc.update("UPDATE operator_verdict SET created_at = ? WHERE event_id = ?", reviewedAt, eventId);
	}

	@Test
	@DisplayName("이벤트 0건·텔레그램 미연결: 건물·세대 이름, 미확인 0, 빈 목록, 검토 결과 null, NOT_LINKED")
	void empty() {
		MyHomeResponse home = home();

		assertThat(home.unit()).isEqualTo(new UnitInfo(UNIT_A, "301호", 90L, "테스트빌라"));
		assertThat(home.unconfirmedCount()).isZero();
		assertThat(home.recentEvents()).isEmpty();
		assertThat(home.latestReview()).isNull();
		assertThat(home.telegram()).isEqualTo(TelegramLinkStatus.notLinked());
	}

	@Test
	@DisplayName("세대가 없는 사용자·운영자는 403")
	void forbidden() {
		for (AuthUser user : List.of(new AuthUser(OPERATOR, Role.OPERATOR, null),
				new AuthUser(USER_A1, Role.RESIDENT, null))) {
			assertThatThrownBy(() -> this.service.get(user)).isInstanceOfSatisfying(ApiException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
		}
	}

	@Nested
	@DisplayName("미확인 개수")
	class UnconfirmedCount {

		@Test
		@DisplayName("목록 한 페이지(최대 100건)를 넘어도 정확한 개수")
		void overOnePage() {
			for (int n = 1; n <= 103; n++) {
				MyHomeServiceDbTest.this.fx.event("f0000000-0000-4000-8000-%012d".formatted(n), ZONE_A,
						BASE.minusMinutes(n));
			}
			MyHomeServiceDbTest.this.fx.response("f0000000-0000-4000-8000-000000000001", USER_A1, "SUSPICIOUS");

			MyHomeResponse result = home();
			assertThat(result.unconfirmedCount()).isEqualTo(102);
			assertThat(result.unansweredEvents()).extracting(MyEventItem::eventId)
				.containsExactly(id("02"), id("03"), id("04"));
		}

		@Test
		@DisplayName("세대 단위: 같은 세대 다른 사용자가 응답하면 빠지고, 다른 세대만 응답했으면 센다")
		void perUnit() {
			MyHomeServiceDbTest.this.fx.event(id("01"), ZONE_A, BASE).event(id("02"), ZONE_AB, BASE);
			MyHomeServiceDbTest.this.fx.response(id("01"), USER_A2, "UNSURE");
			MyHomeServiceDbTest.this.fx.response(id("02"), USER_B, "SUSPICIOUS");

			assertThat(home().unconfirmedCount()).isEqualTo(1);
		}

		@Test
		@DisplayName("신고된 이벤트는 빠진다. 다른 세대가 먼저 신고해 우리 세대가 응답할 수 없는 것도 빠진다")
		void reportedExcluded() {
			MyHomeServiceDbTest.this.fx.event(id("01"), ZONE_A, BASE).report(id("01"), USER_A1, "PENDING");
			MyHomeServiceDbTest.this.fx.event(id("02"), ZONE_AB, BASE).report(id("02"), USER_B, "PENDING");
			MyHomeServiceDbTest.this.fx.event(id("03"), ZONE_AB, BASE);

			assertThat(home().unconfirmedCount()).isEqualTo(1);
		}

		@Test
		@DisplayName("주의 이벤트도 세고, 열람은 개수를 바꾸지 않는다")
		void cautionAndViewed() {
			MyHomeServiceDbTest.this.fx.event(id("01"), ZONE_A, "CAUTION", "LOITERING", BASE)
				.view(id("01"), USER_A1);

			assertThat(home().unconfirmedCount()).isEqualTo(1);
		}

	}

	@Test
	@DisplayName("공용 영역(매핑이 잘못 들어간 것 포함)과 다른 세대 이벤트는 모든 항목에서 빠진다 (D-04)")
	void otherEventsExcluded() {
		this.fx.event(id("01"), ZONE_COMMON, BASE).event(id("02"), ZONE_COMMON_BAD, BASE).event(id("03"), ZONE_C, BASE);
		reviewed(id("04"), ZONE_C, BASE, USER_C, "TRUE_POSITIVE", BASE);
		reviewed(id("05"), ZONE_COMMON_BAD, BASE, USER_A1, "TRUE_POSITIVE", BASE);

		MyHomeResponse home = home();

		assertThat(home.unconfirmedCount()).isZero();
		assertThat(home.recentEvents()).isEmpty();
		assertThat(home.latestReview()).isNull();
	}

	@Test
	@DisplayName("최근 이벤트 2개는 목록 API(U03)의 앞 2개와 같다")
	void recentEventsSameAsList() {
		this.fx.event(id("01"), ZONE_A, BASE.minusHours(3));
		reviewed(id("02"), ZONE_A, BASE.minusHours(2), USER_A1, "FALSE_POSITIVE", BASE);
		this.fx.event(id("03"), ZONE_AB, "CAUTION", "LOITERING", BASE.minusHours(1)).view(id("03"), USER_A1);

		List<MyEventItem> recent = home().recentEvents();

		assertThat(recent).extracting(MyEventItem::eventId).containsExactly(id("03"), id("02"));
		assertThat(recent).isEqualTo(this.eventService
			.list(new MyEventFilter(null, null, null, null, null), A1, 0, 20)
			.items()
			.subList(0, 2));
	}

	@Nested
	@DisplayName("최근 검토 결과")
	class Latest {

		@Test
		@DisplayName("감지 시각이 아니라 판정 시각이 가장 늦은 것")
		void byReviewedAt() {
			reviewed(id("01"), ZONE_A, BASE.minusDays(2), USER_A1, "INCONCLUSIVE", BASE.plusHours(5));
			reviewed(id("02"), ZONE_A, BASE.minusDays(1), USER_A1, "FALSE_POSITIVE", BASE.plusHours(1));

			assertThat(home().latestReview()).isEqualTo(new LatestReview(id("01"), KstTime.toApi(BASE.minusDays(2)),
					"301호 현관", VerdictType.INCONCLUSIVE, KstTime.toApi(BASE.plusHours(5))));
		}

		@Test
		@DisplayName("판정 시각이 같은 초면 나중에 저장한 판정")
		void sameSecond() {
			reviewed(id("02"), ZONE_A, BASE, USER_A1, "FALSE_POSITIVE", BASE);
			reviewed(id("01"), ZONE_A, BASE, USER_A1, "TRUE_POSITIVE", BASE);

			assertThat(home().latestReview().eventId()).isEqualTo(id("01"));
		}

		@Test
		@DisplayName("신고 없이 운영자가 판정한 이벤트는 나오지 않는다 (D-06)")
		void withoutReport() {
			reviewed(id("01"), ZONE_A, BASE, USER_A1, "FALSE_POSITIVE", BASE);
			MyHomeServiceDbTest.this.fx.event(id("02"), ZONE_A, BASE).verdict(id("02"), "TRUE_POSITIVE");
			reviewedAt(id("02"), BASE.plusHours(1));

			assertThat(home().latestReview().eventId()).isEqualTo(id("01"));
		}

		@Test
		@DisplayName("같은 영역의 다른 세대가 신고한 이벤트의 판정도 보인다 (U03 목록과 같음)")
		void reportedByOtherUnit() {
			reviewed(id("01"), ZONE_AB, BASE, USER_B, "FALSE_POSITIVE", BASE);

			assertThat(home().latestReview().eventId()).isEqualTo(id("01"));
		}

	}

	@Nested
	@DisplayName("텔레그램 연결 상태는 GET /api/me/telegram과 같다")
	class Telegram {

		private void expectSameAsTelegramApi(TelegramLinkStatus.Value expected) {
			TelegramLinkStatus telegram = home().telegram();

			assertThat(telegram.status()).isEqualTo(expected);
			assertThat(telegram)
				.isEqualTo(MyHomeServiceDbTest.this.telegramLinkService.status(USER_A1));
		}

		private void linkCode(String createdAt, String expiresAt) {
			MyHomeServiceDbTest.this.jdbc.update("INSERT INTO telegram_link_code (code, user_id, created_at, expires_at) "
					+ "VALUES ('home-test-code', ?, " + createdAt + ", " + expiresAt + ")", USER_A1);
		}

		@Test
		@DisplayName("연결됨")
		void linked() {
			MyHomeServiceDbTest.this.jdbc.update(
					"UPDATE users SET telegram_chat_id = 930100001, telegram_linked_at = ? WHERE id = ?", BASE, USER_A1);

			expectSameAsTelegramApi(TelegramLinkStatus.Value.LINKED);
		}

		@Test
		@DisplayName("연결 대기")
		void pending() {
			linkCode("NOW()", "NOW() + INTERVAL 10 MINUTE");

			expectSameAsTelegramApi(TelegramLinkStatus.Value.PENDING);
		}

		@Test
		@DisplayName("코드 만료")
		void expired() {
			linkCode("NOW() - INTERVAL 1 HOUR", "NOW() - INTERVAL 50 MINUTE");

			expectSameAsTelegramApi(TelegramLinkStatus.Value.EXPIRED);
		}

	}

	@Test
	@DisplayName("열람 기록을 남기지 않는다: 부른 뒤에도 event_view가 그대로이고 이벤트는 미열람")
	void doesNotRecordView() {
		this.fx.event(id("01"), ZONE_A, BASE);
		reviewed(id("02"), ZONE_A, BASE.minusHours(1), USER_A1, "FALSE_POSITIVE", BASE);
		Integer before = this.jdbc.queryForObject("SELECT COUNT(*) FROM event_view", Integer.class);

		home();

		assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM event_view", Integer.class)).isEqualTo(before);
		assertThat(home().recentEvents()).hasSize(2).noneMatch(MyEventItem::viewed);
	}

}
