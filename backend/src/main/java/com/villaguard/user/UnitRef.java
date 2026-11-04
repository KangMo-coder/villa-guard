package com.villaguard.user;

/**
 * 세대 요약 {unit_id, name} (openapi UnitRef). 신고 목록·이벤트 목록·감시영역 응답의 대상 세대에 쓴다.
 */
public record UnitRef(Long unitId, String name) {

	public static UnitRef from(Unit unit) {
		return new UnitRef(unit.getId(), unit.getName());
	}

}
