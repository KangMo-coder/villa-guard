package com.villaguard.user;

/**
 * 사용자 역할 (D-02, D-09). users.role 컬럼 값과 같다.
 * Spring Security 권한 이름은 "ROLE_" + name()
 */
public enum Role {

	/** 주민: 자기 세대 이벤트만 */
	RESIDENT,

	/** 서비스 운영자: 전체 건물 접근 */
	OPERATOR;

	public String authority() {
		return "ROLE_" + name();
	}

}
