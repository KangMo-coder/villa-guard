package com.villaguard.settings;

import com.villaguard.security.AuthUser;
import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * U07 주의 알림 설정 (openapi /api/me/settings). 주민 전용: /api/me/** 는 SecurityConfig에서 RESIDENT만 허용한다.
 */
@RestController
@RequestMapping("/api/me/settings")
public class AlertSettingsController {

	private final AlertSettingsService alertSettingsService;

	public AlertSettingsController(AlertSettingsService alertSettingsService) {
		this.alertSettingsService = alertSettingsService;
	}

	@GetMapping
	public AlertSettings get(@AuthenticationPrincipal AuthUser authUser) {
		return this.alertSettingsService.get(authUser.userId());
	}

	/** 입력 검증은 서비스(잠금)보다 먼저: 잘못된 요청은 트랜잭션을 열지 않는다 */
	@PatchMapping
	public AlertSettings update(@AuthenticationPrincipal AuthUser authUser,
			@Valid @RequestBody AlertSettingsUpdateRequest request) {
		return this.alertSettingsService.update(authUser.userId(), request.cautionAlertEnabled());
	}

}
