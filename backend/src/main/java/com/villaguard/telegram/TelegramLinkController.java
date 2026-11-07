package com.villaguard.telegram;

import com.villaguard.security.AuthUser;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * U07 텔레그램 연결 (openapi /api/me/telegram). 주민 전용: /api/me/** 는 SecurityConfig에서 RESIDENT만 허용한다.
 */
@RestController
@RequestMapping("/api/me/telegram")
public class TelegramLinkController {

	private final TelegramLinkService telegramLinkService;

	public TelegramLinkController(TelegramLinkService telegramLinkService) {
		this.telegramLinkService = telegramLinkService;
	}

	/** 연결 시작: 연결 코드·딥링크 발급. 이미 연결이면 409, 텔레그램이 꺼져 있으면 503 */
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public TelegramLinkStart start(@AuthenticationPrincipal AuthUser authUser) {
		return this.telegramLinkService.start(authUser.userId());
	}

	/** 연결 상태. U07이 연결 대기 중에 주기적으로 부른다 */
	@GetMapping
	public TelegramLinkStatus status(@AuthenticationPrincipal AuthUser authUser) {
		return this.telegramLinkService.status(authUser.userId());
	}

	/** 연결 해제·취소. 이미 미연결이어도 204 */
	@DeleteMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void unlink(@AuthenticationPrincipal AuthUser authUser) {
		this.telegramLinkService.unlink(authUser.userId());
	}

}
