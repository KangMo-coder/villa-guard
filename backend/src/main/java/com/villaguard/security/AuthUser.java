package com.villaguard.security;

import com.villaguard.user.Role;

/**
 * 인증된 주민·운영자. 컨트롤러에서 @AuthenticationPrincipal AuthUser로 받는다.
 *
 * @param userId users.id
 * @param role RESIDENT 또는 OPERATOR
 * @param unitId 주민의 세대 id. 운영자는 null (세대 권한 확인에 사용)
 */
public record AuthUser(Long userId, Role role, Long unitId) {

	public boolean isResident() {
		return this.role == Role.RESIDENT;
	}

	public boolean isOperator() {
		return this.role == Role.OPERATOR;
	}

}
