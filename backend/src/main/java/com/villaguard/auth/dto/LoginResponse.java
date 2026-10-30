package com.villaguard.auth.dto;

import com.villaguard.user.Role;

/**
 * POST /api/auth/login 응답 (openapi LoginResponse).
 * FE는 user.role로 주민(U01)·운영자(A01) 화면을 나눈다.
 */
public record LoginResponse(String accessToken, String tokenType, long expiresIn, LoginUser user) {

	public static LoginResponse bearer(String accessToken, long expiresIn, LoginUser user) {
		return new LoginResponse(accessToken, "Bearer", expiresIn, user);
	}

	/** @param unitId 운영자는 null */
	public record LoginUser(Long userId, Role role, Long unitId) {
	}

}
