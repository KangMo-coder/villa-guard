package com.villaguard.telegram;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

import com.villaguard.common.time.KstTime;

/**
 * POST /api/me/telegram 응답 (openapi TelegramLinkStart).
 *
 * @param status 항상 PENDING
 * @param deepLink 연결 코드를 담은 봇 딥링크. FE는 그대로 연다
 * @param expiresAt 코드 만료 시각(발급 후 10분)
 */
public record TelegramLinkStart(String status, String deepLink, OffsetDateTime expiresAt) {

	public static TelegramLinkStart of(String deepLink, LocalDateTime expiresAt) {
		return new TelegramLinkStart(TelegramLinkStatus.Value.PENDING.name(), deepLink, KstTime.toApi(expiresAt));
	}

}
