package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import com.villaguard.camera.DoorLockPoint;
import com.villaguard.camera.NormalizedRect;
import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ErrorResponse.FieldError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 감시영역 입력 규칙 (D-04, D-16, 화면 정의서 v0.6 9.1·9.2, tables.md 3.7). DB 없이 도는 단위 테스트.
 */
class ZoneRulesTest {

	private static final List<Long> ONE_UNIT = List.of(2L);

	private static RectDto rect(String x, String y, String w, String h) {
		return new RectDto(new BigDecimal(x), new BigDecimal(y), new BigDecimal(w), new BigDecimal(h));
	}

	private static PointDto point(String x, String y) {
		return new PointDto(new BigDecimal(x), new BigDecimal(y));
	}

	private static final RectDto OK_RECT = rect("0.42", "0.18", "0.20", "0.55");

	private static final PointDto OK_POINT = point("0.55", "0.47");

	private static List<String> fields(List<FieldError> errors) {
		return errors.stream().map(FieldError::field).toList();
	}

	@Nested
	@DisplayName("통과")
	class Valid {

		@Test
		@DisplayName("세대 전용: 사각형 + 도어락 + 세대 1개")
		void privateZone() {
			assertThat(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, OK_POINT, ONE_UNIT)).isEmpty();
		}

		@Test
		@DisplayName("공용: 도어락은 선택(담장은 null, 공동현관은 지정), 세대는 빈 배열이나 생략")
		void commonZone() {
			assertThat(ZoneRules.validate(ZoneType.COMMON, OK_RECT, null, List.of())).isEmpty();
			assertThat(ZoneRules.validate(ZoneType.COMMON, OK_RECT, OK_POINT, null)).isEmpty();
		}

		@Test
		@DisplayName("프레임 전체(0, 0, 1, 1)와 경계값(x + width = 1)")
		void boundaries() {
			assertThat(ZoneRules.validate(ZoneType.COMMON, rect("0", "0", "1", "1"), null, null)).isEmpty();
			assertThat(ZoneRules.validate(ZoneType.COMMON, rect("0.7", "0.5", "0.3", "0.5"), point("1", "0"), null))
				.isEmpty();
		}

	}

	@Nested
	@DisplayName("사각형 (프레임 안에 있는지)")
	class RectRules {

		@Test
		@DisplayName("x·y가 음수, 너비·높이가 0 이하이면 칸별로 알려 준다")
		void negativeOrZero() {
			List<FieldError> errors = ZoneRules.validate(ZoneType.COMMON, rect("-0.1", "-0.01", "0", "-0.2"), null,
					null);
			assertThat(fields(errors)).containsExactly("rect.x", "rect.y", "rect.width", "rect.height");
		}

		@Test
		@DisplayName("오른쪽·아래쪽으로 프레임 밖이면 rect")
		void outOfFrame() {
			assertThat(fields(ZoneRules.validate(ZoneType.COMMON, rect("0.9", "0.1", "0.2", "0.5"), null, null)))
				.containsExactly("rect");
			assertThat(fields(ZoneRules.validate(ZoneType.COMMON, rect("0.1", "0.6", "0.2", "0.5"), null, null)))
				.containsExactly("rect");
			assertThat(fields(ZoneRules.validate(ZoneType.COMMON, rect("1", "0", "0.1", "0.1"), null, null)))
				.containsExactly("rect");
		}

		@Test
		@DisplayName("소수 4자리로 버리면 0이 되는 너비는 너무 작다")
		void tooSmall() {
			assertThat(fields(ZoneRules.validate(ZoneType.COMMON, rect("0.1", "0.1", "0.00004", "0.5"), null, null)))
				.containsExactly("rect.width");
		}

		@Test
		@DisplayName("저장 값: 사각형은 소수 4자리 버림 → 프레임 밖으로 밀려나지 않음")
		void toRectFloors() {
			NormalizedRect saved = ZoneRules.toRect(rect("0.33335", "0.123456", "0.66665", "0.5"));
			assertThat(saved.getX()).isEqualByComparingTo("0.3333");
			assertThat(saved.getY()).isEqualByComparingTo("0.1234");
			assertThat(saved.getWidth()).isEqualByComparingTo("0.6666");
			assertThat(saved.getX().add(saved.getWidth())).isLessThanOrEqualTo(BigDecimal.ONE);
		}

	}

	@Nested
	@DisplayName("도어락 위치")
	class DoorLockRules {

		@Test
		@DisplayName("세대 전용인데 도어락 위치가 없으면 door_lock_point")
		void privateNeedsDoorLock() {
			assertThat(fields(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, null, ONE_UNIT)))
				.containsExactly("door_lock_point");
		}

		@Test
		@DisplayName("0~1 밖이면 door_lock_point.x / .y")
		void outOfRange() {
			assertThat(fields(ZoneRules.validate(ZoneType.COMMON, OK_RECT, point("1.2", "-0.1"), null)))
				.containsExactly("door_lock_point.x", "door_lock_point.y");
		}

		@Test
		@DisplayName("저장 값: 소수 4자리 반올림")
		void toPointRounds() {
			DoorLockPoint saved = ZoneRules.toDoorLockPoint(point("0.55555", "0.4"));
			assertThat(saved.getX()).isEqualByComparingTo("0.5556");
			assertThat(ZoneRules.toDoorLockPoint(null)).isNull();
		}

	}

	@Nested
	@DisplayName("대상 세대")
	class UnitRules {

		@Test
		@DisplayName("공용 영역에 세대를 넣으면 unit_ids (D-04, 새 오류 코드 없이 400)")
		void commonWithUnits() {
			assertThat(fields(ZoneRules.validate(ZoneType.COMMON, OK_RECT, null, ONE_UNIT)))
				.containsExactly("unit_ids");
		}

		@Test
		@DisplayName("세대 전용은 1개 이상. 없거나 빈 배열이면 unit_ids")
		void privateNeedsAtLeastOne() {
			assertThat(fields(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, OK_POINT, null)))
				.containsExactly("unit_ids");
			assertThat(fields(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, OK_POINT, List.of())))
				.containsExactly("unit_ids");
		}

		@Test
		@DisplayName("세대 전용은 여러 세대를 고를 수 있다 (다중 선택, D-04·tables.md 3.7)")
		void privateAllowsMultipleUnits() {
			assertThat(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, OK_POINT, List.of(2L, 3L))).isEmpty();
		}

		@Test
		@DisplayName("같은 세대 두 번, 빈 id는 unit_ids")
		void duplicateOrNullUnit() {
			assertThat(fields(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, OK_POINT, List.of(2L, 2L))))
				.containsExactly("unit_ids");
			assertThat(fields(ZoneRules.validate(ZoneType.PRIVATE, OK_RECT, OK_POINT, java.util.Arrays.asList(2L, null))))
				.containsExactly("unit_ids");
		}

	}

	@Test
	@DisplayName("zone_id 형식: 영문 소문자·숫자를 '-'로 이음")
	void zoneIdPattern() {
		for (String ok : List.of("zone-201-door", "zone-common-entrance", "z1")) {
			assertThat(ok).matches(ZoneRules.ZONE_ID_PATTERN);
		}
		for (String bad : List.of("Zone-201", "zone_201", "zone--201", "-zone", "zone-", "zone 201", "영역")) {
			assertThat(bad).doesNotMatch(ZoneRules.ZONE_ID_PATTERN);
		}
	}

}
