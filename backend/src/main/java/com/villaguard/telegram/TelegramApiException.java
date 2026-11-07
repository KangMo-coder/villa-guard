package com.villaguard.telegram;

import java.time.Duration;

/**
 * Bot API 호출 실패. 발송 작업자와 polling은 {@link #kind()}로 다음 동작을 정한다 (tables.md 3.13 상태 전이).
 * 네트워크·시간 초과·5xx·429는 일시적, 400·403은 최종, 401·404는 설정 문제, 409는 polling 충돌.
 * <p>
 * 메시지에는 토큰을 넣지 않는다. RestClient 예외는 토큰이 든 요청 URL을 메시지에 담기 때문에 원인(cause)으로도 붙이지 않는다.
 * 그래서 이 예외는 로그나 notification.last_error에 그대로 남겨도 된다.
 */
public class TelegramApiException extends RuntimeException {

	/** 실패 종류 */
	public enum Kind {

		/** 네트워크·시간 초과·5xx·429. 다음 시도 시각을 미루고 다시 보낸다 */
		TRANSIENT,
		/** 400(채팅 없음 등)·403(봇 차단) 등 그 알림만의 문제. 다시 보내도 같아서 FAILED */
		PERMANENT,
		/**
		 * 401·404. 토큰이 틀린 봇 설정 문제라 특정 알림의 실패가 아니다.
		 * 발송 작업자는 행을 PENDING 그대로(attempt_count도 그대로) 두고 작업 전체를 잠깐 쉰다.
		 * 토큰을 고치면 쌓인 알림이 늦게라도 나간다(D-10 v2.13: 오래된 알림도 보냄). polling도 같이 쉰다
		 */
		CONFIG,
		/** 409. 같은 토큰으로 다른 곳에서 getUpdates 중이거나 webhook이 설정됨 */
		CONFLICT

	}

	private final Kind kind;

	private final Integer httpStatus;

	private final Duration retryAfter;

	public TelegramApiException(Kind kind, Integer httpStatus, Duration retryAfter, String message) {
		super(message);
		this.kind = kind;
		this.httpStatus = httpStatus;
		this.retryAfter = retryAfter;
	}

	public Kind kind() {
		return this.kind;
	}

	/** 텔레그램 error_code(없으면 HTTP 상태). 응답을 못 받은 네트워크 오류면 null */
	public Integer httpStatus() {
		return this.httpStatus;
	}

	/** 429일 때 텔레그램이 알려 준 대기 시간. 없으면 null */
	public Duration retryAfter() {
		return this.retryAfter;
	}

}
