package com.villaguard.resident;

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

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.VerdictType;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * U03 내 세대 이벤트 목록. 데이터는 {@link ResidentEventFixture}이며 각 테스트는 롤백된다.
 *
 * <pre>
 * 최신순: 05(공용, 10분 전) 06(공용인데 301호 매핑, 20분) 04(303호, 30분) 07·01(301호, 1시간 같은 시각)
 *        02(301·302호, 2시간, CAUTION·LOITERING) 03(301호, 3시간, DOOR_TAMPERING)
 * 301호에 보일 것: 07 01 02 03 (같은 시각이면 id가 큰 07이 먼저)
 * </pre>
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class MyEventServiceDbTest extends MySqlTestSupport {

	private static final AuthUser A1 = new AuthUser(USER_A1, Role.RESIDENT, UNIT_A);

	private static final AuthUser B = new AuthUser(USER_B, Role.RESIDENT, UNIT_B);

	private static final AuthUser C = new AuthUser(USER_C, Role.RESIDENT, UNIT_C);

	@Autowired
	private MyEventService service;

	@Autowired
	private JdbcTemplate jdbc;

	private ResidentEventFixture fx;

	@BeforeEach
	void setUp() {
		this.fx = new ResidentEventFixture(this.jdbc).base();
		this.fx.event(id("05"), ZONE_COMMON, BASE.minusMinutes(10));
		this.fx.event(id("06"), ZONE_COMMON_BAD, BASE.minusMinutes(20));
		this.fx.event(id("04"), ZONE_C, BASE.minusMinutes(30));
		this.fx.event(id("07"), ZONE_A, BASE.minusHours(1));
		this.fx.event(id("01"), ZONE_A, BASE.minusHours(1));
		this.fx.event(id("02"), ZONE_AB, "CAUTION", "LOITERING", BASE.minusHours(2));
		this.fx.event(id("03"), ZONE_A, "SUSPECT", "DOOR_TAMPERING", BASE.minusHours(3));
	}

	private static OffsetDateTime kst(LocalDateTime time) {
		return time.atOffset(ZoneOffset.ofHours(9));
	}

	private static MyEventFilter none() {
		return new MyEventFilter(null, null, null, null, null);
	}

	private static List<String> ids(String... nn) {
		return Arrays.stream(nn).map(ResidentEventFixture::id).toList();
	}

	private PageResponse<MyEventItem> list(AuthUser user, MyEventFilter filter) {
		return this.service.list(filter, user, 0, 20);
	}

	private List<String> eventIds(AuthUser user, MyEventFilter filter) {
		return list(user, filter).items().stream().map(MyEventItem::eventId).toList();
	}

	private MyEventItem item(AuthUser user, String nn) {
		return list(user, none()).items()
			.stream()
			.filter((i) -> i.eventId().equals(id(nn)))
			.findFirst()
			.orElseThrow();
	}

	@Nested
	@DisplayName("보이는 이벤트")
	class Visible {

		@Test
		@DisplayName("우리 세대에 매핑된 세대 전용 영역 이벤트만, 감지 시각 최신순 (같은 시각이면 id 순)")
		void onlyMyUnit() {
			PageResponse<MyEventItem> page = list(A1, none());

			assertThat(page.totalCount()).isEqualTo(4);
			assertThat(page.items()).extracting(MyEventItem::eventId)
				.containsExactlyElementsOf(ids("07", "01", "02", "03"));
		}

		@Test
		@DisplayName("공용 영역 이벤트는 빠진다. 공용 영역에 매핑이 잘못 들어가 있어도 빠진다 (D-04)")
		void commonExcluded() {
			assertThat(eventIds(A1, none())).doesNotContain(id("05"), id("06"));
		}

		@Test
		@DisplayName("여러 세대 영역 이벤트는 매핑된 세대 모두에게 보이고, 다른 세대 영역은 보이지 않는다")
		void multiUnitZone() {
			assertThat(eventIds(B, none())).containsExactlyElementsOf(ids("02"));
			assertThat(eventIds(C, none())).containsExactlyElementsOf(ids("04"));
		}

		@Test
		@DisplayName("항목 칸: 영역 이름·등급·행동·감지 시각(+09:00)")
		void itemFields() {
			MyEventItem e02 = item(A1, "02");

			assertThat(e02.zoneId()).isEqualTo(ZONE_AB);
			assertThat(e02.zoneName()).isEqualTo("301·302호 복도");
			assertThat(e02.level()).isEqualTo(EventLevel.CAUTION);
			assertThat(e02.action()).isEqualTo(EventAction.LOITERING);
			assertThat(e02.startedAt()).isEqualTo(kst(BASE.minusHours(2)));
			assertThat(e02.startedAt().getOffset()).isEqualTo(ZoneOffset.ofHours(9));
		}

	}

	@Nested
	@DisplayName("응답·신고·판정 상태")
	class States {

		@Test
		@DisplayName("기록이 없으면 미열람·미확인·응답 없음·신고 없음")
		void empty() {
			MyEventItem e01 = item(A1, "01");

			assertThat(e01.viewed()).isFalse();
			assertThat(e01.confirmed()).isFalse();
			assertThat(e01.response()).isNull();
			assertThat(e01.reportStatus()).isNull();
			assertThat(e01.verdict()).isNull();
		}

		@Test
		@DisplayName("여러 세대 영역: 세대마다 자기 세대 응답만 보인다")
		void responsesNotMixed() {
			MyEventServiceDbTest.this.fx.response(id("02"), USER_A1, "UNSURE");
			MyEventServiceDbTest.this.fx.response(id("02"), USER_B, "SUSPICIOUS");

			assertThat(item(A1, "02").response()).isEqualTo(ResponseType.UNSURE);
			assertThat(item(B, "02").response()).isEqualTo(ResponseType.SUSPICIOUS);
		}

		@Test
		@DisplayName("응답을 바꾸면 최신 값. 같은 세대 다른 사용자의 응답도 세대 응답이다")
		void latestResponse() {
			MyEventServiceDbTest.this.fx.response(id("01"), USER_A1, "UNSURE");
			MyEventServiceDbTest.this.fx.response(id("01"), USER_A1, "SUSPICIOUS");
			MyEventServiceDbTest.this.fx.response(id("07"), USER_A2, "UNSURE");

			MyEventItem e01 = item(A1, "01");
			assertThat(e01.confirmed()).isTrue();
			assertThat(e01.response()).isEqualTo(ResponseType.SUSPICIOUS);
			assertThat(item(A1, "07").response()).isEqualTo(ResponseType.UNSURE);
		}

		@Test
		@DisplayName("신고 검토 대기 → PENDING·판정 없음, 검토 완료 → REVIEWED·판정")
		void reportAndVerdict() {
			MyEventServiceDbTest.this.fx.report(id("01"), USER_A1, "PENDING");
			MyEventServiceDbTest.this.fx.report(id("03"), USER_A1, "REVIEWED").verdict(id("03"), "FALSE_POSITIVE");

			MyEventItem pending = item(A1, "01");
			assertThat(pending.reportStatus()).isEqualTo(ReportStatus.PENDING);
			assertThat(pending.verdict()).isNull();
			assertThat(pending.response()).isEqualTo(ResponseType.NORMAL);
			MyEventItem reviewed = item(A1, "03");
			assertThat(reviewed.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
			assertThat(reviewed.verdict()).isEqualTo(VerdictType.FALSE_POSITIVE);
		}

		@Test
		@DisplayName("신고 없이 운영자가 판정한 이벤트는 판정이 보이지 않는다 (D-06)")
		void verdictWithoutReport() {
			MyEventServiceDbTest.this.fx.verdict(id("07"), "TRUE_POSITIVE");

			MyEventItem e07 = item(A1, "07");
			assertThat(e07.verdict()).isNull();
			assertThat(e07.reportStatus()).isNull();
		}

		@Test
		@DisplayName("다른 세대가 신고한 여러 세대 영역 이벤트: 신고 상태는 보이고 우리 세대는 미확인으로 남는다")
		void otherUnitReported() {
			MyEventServiceDbTest.this.fx.report(id("02"), USER_B, "PENDING");

			MyEventItem e02 = item(A1, "02");
			assertThat(e02.reportStatus()).isEqualTo(ReportStatus.PENDING);
			assertThat(e02.confirmed()).isFalse();
			assertThat(e02.response()).isNull();
		}

		@Test
		@DisplayName("열람은 본인 기준: 같은 세대 다른 사용자·운영자 열람은 영향 없음")
		void viewedByMe() {
			MyEventServiceDbTest.this.fx.view(id("02"), USER_A1).view(id("01"), USER_A2).view(id("03"), OPERATOR);

			assertThat(item(A1, "02").viewed()).isTrue();
			assertThat(item(A1, "01").viewed()).isFalse();
			assertThat(item(A1, "03").viewed()).isFalse();
		}

	}

	@Nested
	@DisplayName("필터")
	class Filters {

		@Test
		@DisplayName("등급")
		void level() {
			assertThat(eventIds(A1, new MyEventFilter(null, null, List.of(EventLevel.CAUTION), null, null)))
				.containsExactlyElementsOf(ids("02"));
		}

		@Test
		@DisplayName("행동 여러 개")
		void actions() {
			assertThat(eventIds(A1, new MyEventFilter(null, null, null,
					List.of(EventAction.DOOR_TAMPERING, EventAction.LOITERING), null)))
				.containsExactlyElementsOf(ids("02", "03"));
		}

		@Test
		@DisplayName("등급·행동을 함께 걸면 둘 다 맞는 것만")
		void levelAndAction() {
			assertThat(eventIds(A1, new MyEventFilter(null, null, List.of(EventLevel.SUSPECT),
					List.of(EventAction.LOITERING, EventAction.DOOR_TAMPERING), null)))
				.containsExactlyElementsOf(ids("03"));
		}

		@Test
		@DisplayName("빈 등급·행동 목록은 필터 없음")
		void emptyLists() {
			assertThat(list(A1, new MyEventFilter(null, null, List.of(), List.of(), null)).totalCount()).isEqualTo(4);
		}

		@Test
		@DisplayName("열람 여부 true / false (본인 기준)")
		void viewed() {
			MyEventServiceDbTest.this.fx.view(id("02"), USER_A1).view(id("01"), USER_A2);

			assertThat(eventIds(A1, new MyEventFilter(null, null, null, null, true)))
				.containsExactlyElementsOf(ids("02"));
			assertThat(eventIds(A1, new MyEventFilter(null, null, null, null, false)))
				.containsExactlyElementsOf(ids("07", "01", "03"));
		}

		@Test
		@DisplayName("기간: from과 같은 시각은 포함, to와 같은 시각은 제외")
		void periodBoundary() {
			assertThat(eventIds(A1,
					new MyEventFilter(kst(BASE.minusHours(2)), kst(BASE.minusHours(1)), null, null, null)))
				.containsExactlyElementsOf(ids("02"));
		}

		@Test
		@DisplayName("기간: Z·밀리초로 보낸 시각도 한국 시간으로 바꿔 같은 경계 (밀리초는 버림)")
		void periodUtcMillis() {
			// 한국 시간 11:00:00 = UTC 02:00:00. 밀리초를 버리므로 to는 11:00:00이고 01·07(11:00:00)은 제외
			OffsetDateTime to = OffsetDateTime.of(2026, 10, 1, 2, 0, 0, 900_000_000, ZoneOffset.UTC);
			OffsetDateTime from = OffsetDateTime.of(2026, 10, 1, 1, 0, 0, 0, ZoneOffset.UTC);

			assertThat(eventIds(A1, new MyEventFilter(from, to, null, null, null)))
				.containsExactlyElementsOf(ids("02"));
		}

		@Test
		@DisplayName("from과 to가 같거나 to가 앞이면 400 (errors[].field = to)")
		void periodInvalid() {
			OffsetDateTime t = kst(BASE);
			for (OffsetDateTime to : List.of(t, t.minusHours(1))) {
				assertThatThrownBy(() -> list(A1, new MyEventFilter(t, to, null, null, null)))
					.isInstanceOfSatisfying(ApiException.class, (ex) -> {
						assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
						assertThat(ex.getErrors().get(0).field()).isEqualTo("to");
					});
			}
		}

	}

	@Nested
	@DisplayName("페이지")
	class Paging {

		@Test
		@DisplayName("두 번째 페이지와 전체 개수")
		void secondPage() {
			PageResponse<MyEventItem> page = MyEventServiceDbTest.this.service.list(none(), A1, 1, 2);

			assertThat(page.page()).isEqualTo(1);
			assertThat(page.size()).isEqualTo(2);
			assertThat(page.totalCount()).isEqualTo(4);
			assertThat(page.items()).extracting(MyEventItem::eventId).containsExactlyElementsOf(ids("02", "03"));
		}

		@Test
		@DisplayName("범위를 넘은 페이지는 빈 목록, 전체 개수는 그대로")
		void beyond() {
			PageResponse<MyEventItem> page = MyEventServiceDbTest.this.service.list(none(), A1, 5, 2);

			assertThat(page.items()).isEmpty();
			assertThat(page.totalCount()).isEqualTo(4);
		}

	}

	@Test
	@DisplayName("세대가 없는 사용자·운영자는 403")
	void forbidden() {
		for (AuthUser user : List.of(new AuthUser(OPERATOR, Role.OPERATOR, null),
				new AuthUser(USER_A1, Role.RESIDENT, null))) {
			assertThatThrownBy(() -> list(user, none())).isInstanceOfSatisfying(ApiException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
		}
	}

}
