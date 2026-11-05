package com.villaguard.operator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import com.villaguard.camera.DoorLockPoint;
import com.villaguard.camera.NormalizedRect;
import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorResponse.FieldError;

/**
 * A06 감시영역 입력 규칙 (D-04, D-16, 화면 정의서 v0.6 9.1·9.2, tables.md 1.2·3.7). DB 없이 판단할 수 있는 것만 여기서 본다.
 * <ul>
 * <li>rect: 원본 전체 프레임 기준 0~1, 좌상단 원점. x·y ≥ 0, width·height > 0, x + width ≤ 1, y + height ≤ 1
 * (DB ck_zone_rect와 같은 조건)</li>
 * <li>door_lock_point: 세대 전용(PRIVATE)은 필수, 공용(COMMON)은 선택(공동현관은 지정, 담장은 null). 있으면 x·y 0~1</li>
 * <li>unit_ids: 공용은 비어 있어야 함(D-04). 세대 전용은 1개 이상, 여러 세대 가능(다중 선택, D-04·tables.md 3.7). 빈 값·중복은 안 됨</li>
 * </ul>
 * 어긋나면 400 INVALID_REQUEST + errors. 별도 업무 코드(6.3)는 만들지 않는다(api-conventions 6.3 아래 메모).
 * <p>
 * DB는 소수 4자리(DECIMAL(5,4))라서, 드래그로 나온 긴 소수는 4자리로 맞춰 저장한다. 사각형은 버림(DOWN)으로 맞춰
 * 반올림 때문에 프레임 밖으로 밀려나지 않게 하고, 버린 뒤에도 너비·높이가 0보다 커야 한다.
 */
public final class ZoneRules {

	/** zone_id 형식: 영문 소문자·숫자를 '-'로 이은 것 (contracts 예: zone-201-door, zone-common-entrance) */
	public static final String ZONE_ID_PATTERN = "^[a-z0-9]+(-[a-z0-9]+)*$";

	private static final int SCALE = 4;

	private ZoneRules() {
	}

	/** 규칙에 어긋나면 400 INVALID_REQUEST + errors를 던진다 */
	public static void check(ZoneFields fields) {
		List<FieldError> errors = validate(fields.type(), fields.rect(), fields.doorLockPoint(), fields.unitIds());
		if (!errors.isEmpty()) {
			throw ApiException.invalid(errors);
		}
	}

	public static List<FieldError> validate(ZoneType type, RectDto rect, PointDto doorLockPoint, List<Long> unitIds) {
		List<FieldError> errors = new ArrayList<>();
		validateRect(rect, errors);
		validateDoorLock(type, doorLockPoint, errors);
		validateUnits(type, unitIds, errors);
		return errors;
	}

	private static void validateRect(RectDto rect, List<FieldError> errors) {
		// null 칸은 @Valid(@NotNull)가 이미 rect.x 등으로 알려 준다
		if (rect == null || rect.x() == null || rect.y() == null || rect.width() == null || rect.height() == null) {
			return;
		}
		int before = errors.size();
		if (rect.x().signum() < 0) {
			errors.add(new FieldError("rect.x", "0 이상이어야 해요."));
		}
		if (rect.y().signum() < 0) {
			errors.add(new FieldError("rect.y", "0 이상이어야 해요."));
		}
		if (rect.width().signum() <= 0) {
			errors.add(new FieldError("rect.width", "0보다 커야 해요."));
		}
		if (rect.height().signum() <= 0) {
			errors.add(new FieldError("rect.height", "0보다 커야 해요."));
		}
		if (errors.size() > before) {
			return;
		}
		if (rect.x().add(rect.width()).compareTo(BigDecimal.ONE) > 0) {
			errors.add(new FieldError("rect", "사각형이 프레임 오른쪽 밖으로 나가요. x + width는 1 이하여야 해요."));
		}
		if (rect.y().add(rect.height()).compareTo(BigDecimal.ONE) > 0) {
			errors.add(new FieldError("rect", "사각형이 프레임 아래쪽 밖으로 나가요. y + height는 1 이하여야 해요."));
		}
		if (errors.size() > before) {
			return;
		}
		if (floor(rect.width()).signum() <= 0) {
			errors.add(new FieldError("rect.width", "너무 작아요. 0.0001 이상이어야 해요."));
		}
		if (floor(rect.height()).signum() <= 0) {
			errors.add(new FieldError("rect.height", "너무 작아요. 0.0001 이상이어야 해요."));
		}
	}

	private static void validateDoorLock(ZoneType type, PointDto point, List<FieldError> errors) {
		if (point == null) {
			if (type == ZoneType.PRIVATE) {
				errors.add(new FieldError("door_lock_point", "세대 전용 영역은 도어락 위치가 필요해요."));
			}
			return;
		}
		if (point.x() != null && !inUnitRange(point.x())) {
			errors.add(new FieldError("door_lock_point.x", "0~1 사이여야 해요."));
		}
		if (point.y() != null && !inUnitRange(point.y())) {
			errors.add(new FieldError("door_lock_point.y", "0~1 사이여야 해요."));
		}
	}

	private static void validateUnits(ZoneType type, List<Long> unitIds, List<FieldError> errors) {
		List<Long> ids = (unitIds == null) ? List.of() : unitIds;
		if (type == ZoneType.COMMON) {
			if (!ids.isEmpty()) {
				errors.add(new FieldError("unit_ids", "공용 영역은 대상 세대를 지정하지 않아요."));
			}
			return;
		}
		if (ids.isEmpty()) {
			errors.add(new FieldError("unit_ids", "세대 전용 영역은 대상 세대를 1개 이상 지정해 주세요."));
		}
		else if (ids.stream().anyMatch(Objects::isNull)) {
			errors.add(new FieldError("unit_ids", "빈 세대 id가 있어요."));
		}
		else if (new HashSet<>(ids).size() != ids.size()) {
			errors.add(new FieldError("unit_ids", "같은 세대가 두 번 들어 있어요."));
		}
	}

	/** 검증을 통과한 사각형을 DB 값(소수 4자리, 버림)으로 */
	public static NormalizedRect toRect(RectDto rect) {
		return new NormalizedRect(floor(rect.x()), floor(rect.y()), floor(rect.width()), floor(rect.height()));
	}

	/** 검증을 통과한 도어락 위치를 DB 값(소수 4자리, 반올림)으로. 없으면 null */
	public static DoorLockPoint toDoorLockPoint(PointDto point) {
		if (point == null) {
			return null;
		}
		return new DoorLockPoint(point.x().setScale(SCALE, RoundingMode.HALF_UP),
				point.y().setScale(SCALE, RoundingMode.HALF_UP));
	}

	private static BigDecimal floor(BigDecimal value) {
		return value.setScale(SCALE, RoundingMode.DOWN);
	}

	private static boolean inUnitRange(BigDecimal value) {
		return value.signum() >= 0 && value.compareTo(BigDecimal.ONE) <= 0;
	}

}
