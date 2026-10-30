package com.villaguard.auth;

import com.villaguard.auth.dto.LoginRequest;
import com.villaguard.auth.dto.LoginResponse;
import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 인증 API (/api/auth, 인증 없음).
 * 로그아웃 API는 없다. FE가 토큰을 지우고 로그인 화면으로 이동한다(D-09).
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private final AuthService authService;

	public AuthController(AuthService authService) {
		this.authService = authService;
	}

	/** U01·A01 로그인. 주민·운영자가 같은 API를 쓴다 */
	@PostMapping("/login")
	public LoginResponse login(@Valid @RequestBody LoginRequest request) {
		return this.authService.login(request);
	}

}
