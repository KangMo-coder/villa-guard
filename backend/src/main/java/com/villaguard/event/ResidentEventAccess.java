package com.villaguard.event;

import com.villaguard.camera.Zone;
import com.villaguard.camera.ZoneType;
import com.villaguard.camera.ZoneUnitId;
import com.villaguard.camera.ZoneUnitRepository;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.security.AuthUser;
import org.springframework.stereotype.Component;

/**
 * 주민이 이벤트에 접근할 수 있는지 확인한다 (D-04, BE-10). U04 상세·응답·U05 신고가 같이 쓴다.
 * <ul>
 * <li>세대 전용(PRIVATE) 영역이고, 현재 zone_unit에 주민의 세대가 매핑되어 있어야 한다 (U03 목록과 같은 기준)</li>
 * <li>공용(COMMON) 영역은 매핑이 잘못 들어가 있어도 막는다 (tables.md 1.2)</li>
 * </ul>
 * 이벤트별 대상 세대를 따로 저장하지 않으므로 운영 중 영역의 대상 세대를 바꾸면 지난 이벤트 권한도 바뀐다
 * (BE-8 MVP 한계, README '운영자 API (BE-8)').
 */
@Component
public class ResidentEventAccess {

	private final ZoneUnitRepository zoneUnitRepository;

	public ResidentEventAccess(ZoneUnitRepository zoneUnitRepository) {
		this.zoneUnitRepository = zoneUnitRepository;
	}

	/** 주민이 이 이벤트를 볼 수 있는지. 주민이 아니거나 세대가 없으면 false */
	public boolean canAccess(AuthUser resident, Event event) {
		if (resident == null || !resident.isResident() || resident.unitId() == null) {
			return false;
		}
		Zone zone = event.getZone();
		return zone.getType() == ZoneType.PRIVATE
				&& this.zoneUnitRepository.existsById(new ZoneUnitId(zone.getId(), resident.unitId()));
	}

	/** 볼 수 없으면 403 FORBIDDEN */
	public void check(AuthUser resident, Event event) {
		if (!canAccess(resident, event)) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
	}

}
