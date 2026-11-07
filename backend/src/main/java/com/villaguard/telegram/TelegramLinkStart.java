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

	/** 딥링크의 연결 코드(start= 뒤)는 가린다. 로그에 찍혀도 남이 그 코드로 연결하지 못하게 */
	@Override
	public String toString() {
		return "TelegramLinkStart[status=" + this.status + ", deepLink=" + maskCode(this.deepLink) + ", expiresAt="
				+ this.expiresAt + "]";
	}

	static String maskCode(String deepLink) {
		if (deepLink == null) {
			return null;
		}
		int start = deepLink.indexOf("start=");
		return (start < 0) ? deepLink : deepLink.substring(0, start + "start=".length()) + "(가림)";
	}

}
