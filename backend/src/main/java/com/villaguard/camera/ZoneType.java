package com.villaguard.camera;

/**
 * 감시영역 유형 (zone.type, D-04, D-16).
 */
public enum ZoneType {

	/** 세대 전용. 도어락 위치 필수 (ck_zone_private_door), 세대와 매핑해 주민에게 알림 */
	PRIVATE,

	/** 공용(공동현관·담장). 운영자만 보고 세대와 매핑하지 않음 (D-04, BE-8에서 검증) */
	COMMON

}
