package com.villaguard.telegram;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

import com.villaguard.common.time.KstTime;

/**
 * GET /api/me/telegram 응답 (openapi TelegramLinkStatus, api-conventions 8.3).
 *
 * @param status 연결 상태
 * @param linkedAt 연결된 시각. LINKED일 때만
 * @param expiresAt 대기 중인 코드의 만료 시각. PENDING일 때만
 */
public record TelegramLinkStatus(Value status, OffsetDateTime linkedAt, OffsetDateTime expiresAt) {

	/** 연결 상태 (openapi TelegramLinkStatusValue) */
	public enum Value {

		/** users.telegram_chat_id가 있음 */
		LINKED,
		/** 미사용 코드가 만료 전 */
		PENDING,
		/** 미사용 코드가 만료됨 */
		EXPIRED,
		/** 그 밖의 경우(코드가 없음, 연결했다가 해제함, 연결 취소) */
		NOT_LINKED

	}

	public static TelegramLinkStatus linked(LocalDateTime linkedAt) {
		return new TelegramLinkStatus(Value.LINKED, KstTime.toApi(linkedAt), null);
	}

	public static TelegramLinkStatus pending(LocalDateTime expiresAt) {
		return new TelegramLinkStatus(Value.PENDING, null, KstTime.toApi(expiresAt));
	}

	public static TelegramLinkStatus expired() {
		return new TelegramLinkStatus(Value.EXPIRED, null, null);
	}

	public static TelegramLinkStatus notLinked() {
		return new TelegramLinkStatus(Value.NOT_LINKED, null, null);
	}

}
