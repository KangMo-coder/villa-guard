package com.villaguard.user;

/**
 * GET /api/me 응답 (openapi Me). 운영자는 세대가 없어서 unit이 null.
 */
public record MeResponse(Long userId, String loginId, Role role, UnitInfo unit) {

	public static MeResponse from(User user) {
		Unit unit = user.getUnit();
		UnitInfo unitInfo = (unit == null) ? null
				: new UnitInfo(unit.getId(), unit.getName(), unit.getBuilding().getId(),
						unit.getBuilding().getName());
		return new MeResponse(user.getId(), user.getLoginId(), user.getRole(), unitInfo);
	}

	public record UnitInfo(Long unitId, String name, Long buildingId, String buildingName) {
	}

}
