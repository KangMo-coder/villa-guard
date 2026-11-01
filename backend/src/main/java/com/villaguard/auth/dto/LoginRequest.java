package com.villaguard.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** POST /api/auth/login 요청 {login_id, password} */
public record LoginRequest(
		@NotBlank(message = "아이디를 입력해 주세요.") @Size(max = 50, message = "아이디는 50자 이하예요.") String loginId,
		@NotBlank(message = "비밀번호를 입력해 주세요.") String password) {

	/** 로그·예외 메시지에 비밀번호가 찍히지 않게 함 */
	@Override
	public String toString() {
		return "LoginRequest[loginId=" + this.loginId + "]";
	}

}
