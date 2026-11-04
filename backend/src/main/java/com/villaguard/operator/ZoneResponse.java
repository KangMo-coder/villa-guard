package com.villaguard.operator;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.Zone;
import com.villaguard.camera.ZoneType;
import com.villaguard.common.time.KstTime;
import com.villaguard.user.UnitRef;

/**
 * A06 감시영역 (openapi OperatorZone). 워커 config와 달리 이름·대상 세대·시각을 함께 준다.
 *
 * @param units 대상 세대. 공용 영역은 빈 배열
 * @param updatedAt 영역 칸(이름·유형·사각형·도어락)이 마지막으로 바뀐 시각
 */
public record ZoneResponse(String zoneId, String cameraId, String name, ZoneType type, RectDto rect,
		PointDto doorLockPoint, List<UnitRef> units, OffsetDateTime createdAt, OffsetDateTime updatedAt) {

	static ZoneResponse of(Zone zone, List<UnitRef> units) {
		return new ZoneResponse(zone.getId(), zone.getCamera().getId(), zone.getName(), zone.getType(),
				RectDto.from(zone.getRect()), PointDto.from(zone.getDoorLockPoint()), units,
				KstTime.toApi(zone.getCreatedAt()), KstTime.toApi(zone.getUpdatedAt()));
	}

}
