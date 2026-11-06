package com.villaguard.operator;

import java.time.OffsetDateTime;

import com.villaguard.camera.Camera;
import com.villaguard.common.time.KstTime;
import com.villaguard.user.Unit;

/**
 * A06에서 카메라·대상 세대를 고를 때 쓰는 조회 전용 항목.
 * 카메라·세대 등록·수정(A05·A03·A04)은 Could라 만들지 않고 시드로 대신한다(D-03).
 */
public final class CatalogItems {

	private CatalogItems() {
	}

	/**
	 * 운영자 카메라 목록 항목 (openapi OperatorCamera). RTSP 주소·스냅샷 키는 내보내지 않는다(api-conventions 4장).
	 *
	 * @param configUpdatedAt 감시영역이 마지막으로 바뀐 시각 (워커 config의 updated_at과 같은 값)
	 */
	public record CameraItem(String cameraId, Long buildingId, String name, int width, int height,
			OffsetDateTime configUpdatedAt) {

		static CameraItem from(Camera camera) {
			return new CameraItem(camera.getId(), camera.getBuilding().getId(), camera.getName(), camera.getWidth(),
					camera.getHeight(), KstTime.toApi(camera.getConfigUpdatedAt()));
		}

	}

	/** 운영자 세대 목록 항목 (openapi OperatorUnit) */
	public record UnitItem(Long unitId, Long buildingId, String name) {

		static UnitItem from(Unit unit) {
			return new UnitItem(unit.getId(), unit.getBuilding().getId(), unit.getName());
		}

	}

}
