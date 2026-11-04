package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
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
import com.villaguard.user.Role;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * A07 운영자 이벤트 목록·확인 처리. 샘플 시드(V1.2) 이벤트 10개를 쓰고 각 테스트는 롤백된다.
 *
 * <pre>
 * 최신순: 06(2분 전) 01(10분) 02(1시간) 03(3시간) 07(5시간) 10(6시간) 04(1일) 08(27시간) 05(2일) 09(40일)
 * 201호 영역: 01~06 / 202호 영역: 07·08·09 / 공용: 10
 * CAUTION: 03·06·08, DOOR_TAMPERING: 09, 운영자(1) 열람: 05·07·10, 운영자 확인: 07·10
 * </pre>
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class OperatorEventServiceDbTest extends MySqlTestSupport {

	private static final AuthUser OPERATOR = new AuthUser(1L, Role.OPERATOR, null);

	@Autowired
	private OperatorEventService service;

	@Autowired
	private EntityManager em;

	@Autowired
	private JdbcTemplate jdbc;

	private static String e(String nn) {
		return "e0000000-0000-4000-8000-0000000000" + nn;
	}

	private static List<String> ids(String... nn) {
		return java.util.Arrays.stream(nn).map(OperatorEventServiceDbTest::e).toList();
	}

	private PageResponse<OperatorEventItem> list(OperatorEventFilter filter) {
		return this.service.list(filter, OPERATOR, 0, 20);
	}

	private static OperatorEventFilter none() {
		return new OperatorEventFilter(null, null, null, null, null, null, null);
	}

	private List<String> eventIds(OperatorEventFilter filter) {
		return list(filter).items().stream().map(OperatorEventItem::eventId).toList();
	}

	@Nested
	@DisplayName("목록·필터")
	class Filters {

		@Test
		@DisplayName("필터 없음: 세대 전용·공용 10개 모두, 감지 시각 최신순")
		void all() {
			PageResponse<OperatorEventItem> page = list(none());
			assertThat(page.totalCount()).isEqualTo(10);
			assertThat(page.items()).extracting(OperatorEventItem::eventId)
				.containsExactlyElementsOf(ids("06", "01", "02", "03", "07", "10", "04", "08", "05", "09"));
		}

		@Test
		@DisplayName("영역 유형: 공용만 / 세대 전용만")
		void zoneType() {
			assertThat(eventIds(new OperatorEventFilter(null, null, ZoneType.COMMON, null, null, null, null)))
				.containsExactlyElementsOf(ids("10"));
			assertThat(list(new OperatorEventFilter(null, null, ZoneType.PRIVATE, null, null, null, null)).totalCount())
				.isEqualTo(9);
		}

		@Test
		@DisplayName("세대: 202호(3)에 매핑된 영역의 이벤트")
		void unit() {
			assertThat(eventIds(new OperatorEventFilter(null, null, null, 3L, null, null, null)))
				.containsExactlyElementsOf(ids("07", "08", "09"));
		}

		@Test
		@DisplayName("등급·행동 (여러 값)")
		void levelAndAction() {
			assertThat(eventIds(new OperatorEventFilter(null, null, null, null, List.of(EventLevel.CAUTION), null, null)))
				.containsExactlyElementsOf(ids("06", "03", "08"));
			assertThat(eventIds(new OperatorEventFilter(null, null, null, null, null,
					List.of(EventAction.DOOR_TAMPERING, EventAction.WALL_CLIMBING), null)))
				.containsExactlyElementsOf(ids("09"));
		}

		@Test
		@DisplayName("열람: 운영자 본인 기준 (주민 열람은 보지 않음)")
		void viewedByOperator() {
			assertThat(eventIds(new OperatorEventFilter(null, null, null, null, null, null, true)))
				.containsExactlyElementsOf(ids("07", "10", "05"));
			// 02·03·04는 주민만 열람 → 운영자에게는 미열람
			assertThat(eventIds(new OperatorEventFilter(null, null, null, null, null, null, false)))
				.containsExactlyElementsOf(ids("06", "01", "02", "03", "04", "08", "09"));
		}

		@Test
		@DisplayName("기간: from 포함, to 미포함")
		void period() {
			OffsetDateTime now = OffsetDateTime.now(java.time.ZoneId.of("Asia/Seoul"));
			assertThat(eventIds(new OperatorEventFilter(now.minusHours(4), now.minusMinutes(30), null, null, null,
					null, null)))
				.containsExactlyElementsOf(ids("02", "03"));
		}

		@Test
		@DisplayName("끝 시각이 시작 시각보다 앞이면 400 (errors[].field = to)")
		void periodReversed() {
			OffsetDateTime now = OffsetDateTime.now();
			assertThatThrownBy(() -> list(new OperatorEventFilter(now, now.minusHours(1), null, null, null, null, null)))
				.isInstanceOfSatisfying(ApiException.class, (ex) -> {
					assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
					assertThat(ex.getErrors().get(0).field()).isEqualTo("to");
				});
		}

		@Test
		@DisplayName("여러 필터를 함께 + 페이지")
		void combinedAndPaging() {
			assertThat(eventIds(new OperatorEventFilter(null, null, ZoneType.PRIVATE, 2L, List.of(EventLevel.SUSPECT),
					null, null)))
				.containsExactlyElementsOf(ids("01", "02", "04", "05"));

			PageResponse<OperatorEventItem> second = OperatorEventServiceDbTest.this.service.list(none(), OPERATOR, 1,
					3);
			assertThat(second.totalCount()).isEqualTo(10);
			assertThat(second.items()).extracting(OperatorEventItem::eventId)
				.containsExactlyElementsOf(ids("03", "07", "10"));
		}

	}

	@Test
	@DisplayName("항목 칸: 주민 응답·신고·판정·운영자 확인이 각각 따로 나온다")
	void itemStates() {
		List<OperatorEventItem> items = list(none()).items();
		OperatorEventItem e01 = find(items, "01");
		assertThat(e01.confirmed()).isFalse();
		assertThat(e01.response()).isNull();
		assertThat(e01.confidence()).isEqualByComparingTo("0.912");
		assertThat(e01.units()).extracting((u) -> u.name()).containsExactly("201호");

		OperatorEventItem e05 = find(items, "05");
		assertThat(e05.response()).isEqualTo(ResponseType.NORMAL);
		assertThat(e05.confirmed()).isTrue();
		assertThat(e05.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
		assertThat(e05.verdict()).isEqualTo(VerdictType.FALSE_POSITIVE);
		assertThat(e05.viewed()).isTrue();

		OperatorEventItem e07 = find(items, "07");
		assertThat(e07.response()).isEqualTo(ResponseType.SUSPICIOUS);
		assertThat(e07.reportStatus()).isNull();
		assertThat(e07.verdict()).isEqualTo(VerdictType.TRUE_POSITIVE);
		assertThat(e07.operatorCheckedAt()).isNotNull();

		OperatorEventItem e10 = find(items, "10");
		assertThat(e10.zoneType()).isEqualTo(ZoneType.COMMON);
		assertThat(e10.units()).isEmpty();
		assertThat(e10.confirmed()).isFalse();
	}

	private static OperatorEventItem find(List<OperatorEventItem> items, String nn) {
		return items.stream().filter((i) -> i.eventId().equals(e(nn))).findFirst().orElseThrow();
	}

	@Nested
	@DisplayName("운영자 확인 처리")
	class Check {

		@Test
		@DisplayName("처음 확인: 시각·운영자 저장. 다시 눌러도 처음 값 그대로 (멱등)")
		void firstAndRepeat() {
			OperatorEventService.CheckResult first = OperatorEventServiceDbTest.this.service.check(e("01"), OPERATOR);
			assertThat(first.operatorCheckedAt()).isNotNull();
			assertThat(first.operatorCheckedBy()).isEqualTo(1L);

			OperatorEventService.CheckResult again = OperatorEventServiceDbTest.this.service.check(e("01"), OPERATOR);
			assertThat(again.operatorCheckedAt()).isEqualTo(first.operatorCheckedAt());

			OperatorEventServiceDbTest.this.em.flush();
			assertThat(OperatorEventServiceDbTest.this.jdbc.queryForObject(
					"SELECT operator_checked_by FROM event WHERE id = ?", Long.class, e("01")))
				.isEqualTo(1L);
		}

		@Test
		@DisplayName("시드에서 이미 확인한 이벤트(07): 기존 확인 시각을 돌려준다")
		void alreadyChecked() {
			OffsetDateTime seeded = find(list(none()).items(), "07").operatorCheckedAt();

			assertThat(OperatorEventServiceDbTest.this.service.check(e("07"), OPERATOR).operatorCheckedAt())
				.isEqualTo(seeded);
		}

		@Test
		@DisplayName("없는 이벤트 404, 주민 403")
		void errors() {
			assertThatThrownBy(() -> OperatorEventServiceDbTest.this.service.check(e("99"), OPERATOR))
				.isInstanceOfSatisfying(ApiException.class,
						(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
			assertThatThrownBy(() -> OperatorEventServiceDbTest.this.service.check(e("01"),
					new AuthUser(3L, Role.RESIDENT, 2L)))
				.isInstanceOfSatisfying(ApiException.class,
						(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
		}

	}

}
