package com.villaguard.camera;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.time.KstTime;

/**
 * 워커 카메라 설정 응답 (contracts 3.4, openapi CameraConfig).
 * 세대 매핑은 넣지 않는다. 알림 대상은 백엔드만 안다(D-05).
 *
 * @param updatedAt camera.config_updated_at. 워커가 5분마다 비교해 바뀌면 영역을 교체한다
 */
public record CameraConfigResponse(String cameraId, int width, int height, List<ZoneConfig> zones,
		OffsetDateTime updatedAt) {

	public static CameraConfigResponse of(Camera camera, List<Zone> zones) {
		List<ZoneConfig> items = zones.stream().map(ZoneConfig::from).toList();
		return new CameraConfigResponse(camera.getId(), camera.getWidth(), camera.getHeight(), items,
				KstTime.toApi(camera.getConfigUpdatedAt()));
	}

	/** openapi CameraZone. door_lock_point는 세대 전용이면 항상 있고, 공용이면 없을 때 null (D-16) */
	public record ZoneConfig(String zoneId, ZoneType type, RectDto rect, PointDto doorLockPoint) {

		static ZoneConfig from(Zone zone) {
			return new ZoneConfig(zone.getId(), zone.getType(), RectDto.from(zone.getRect()),
					PointDto.from(zone.getDoorLockPoint()));
		}

	}

}
