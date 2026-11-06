package com.villaguard.notification;

import java.time.Duration;
import java.util.List;

import com.villaguard.telegram.TelegramApiException;

/**
 * 발송 실패 뒤 할 일 (tables.md 3.13 상태 전이). attempt_count는 텔레그램에 실제로 보내 본 횟수이고 CONFIG·429는 세지 않는다.
 * <ul>
 * <li>일시적 실패(네트워크·5xx, 발송 중 409): 30초·1분·2분·5분 뒤 다시. 5번째 실패는 FAILED</li>
 * <li>429: retry_after 뒤(없으면 5초). 횟수를 세지 않고 작업자 전체도 그만큼 쉰다</li>
 * <li>설정 문제(401·404): 1분 뒤. 횟수를 세지 않고 작업자 전체도 쉰다. 토큰을 고치면 쌓인 알림이 늦게라도 나간다(D-10 v2.13)</li>
 * <li>최종 실패(400·403 봇 차단 등): 바로 FAILED. 403이어도 연결은 자동으로 해제하지 않는다</li>
 * </ul>
 */
public final class RetryPolicy {

	/** n번째 일시적 실패 뒤 기다릴 시간 (1~4번째) */
	static final List<Duration> BACKOFF = List.of(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2),
			Duration.ofMinutes(5));

	/** 최대 시도 횟수. 이만큼 일시적으로 실패하면 FAILED */
	static final int MAX_ATTEMPTS = 5;

	static final Duration CONFIG_PAUSE = Duration.ofMinutes(1);

	static final Duration DEFAULT_RETRY_AFTER = Duration.ofSeconds(5);

	private static final int TOO_MANY_REQUESTS = 429;

	public enum Action {

		/** PENDING 유지, delay 뒤 다시 */
		RETRY,
		/** FAILED */
		FAIL,
		/** PENDING 유지, delay 뒤 다시. 알림 자체의 실패가 아니라 작업자 전체가 쉰다 */
		DEFER

	}

	/**
	 * @param action 할 일
	 * @param delay 다음 시도까지 (FAIL이면 null)
	 * @param countAttempt attempt_count를 올릴지
	 */
	public record Decision(Action action, Duration delay, boolean countAttempt) {

		/** 작업자 전체가 delay만큼 쉬어야 하는지 (CONFIG·429) */
		public boolean pausesDispatcher() {
			return this.action == Action.DEFER;
		}

	}

	private RetryPolicy() {
	}

	/**
	 * @param e 발송 실패
	 * @param attemptsSoFar 이번 시도 전까지의 attempt_count
	 */
	public static Decision decide(TelegramApiException e, int attemptsSoFar) {
		return switch (e.kind()) {
			case CONFIG -> new Decision(Action.DEFER, CONFIG_PAUSE, false);
			case PERMANENT -> new Decision(Action.FAIL, null, true);
			case TRANSIENT, CONFLICT -> {
				if (e.httpStatus() != null && e.httpStatus() == TOO_MANY_REQUESTS) {
					yield new Decision(Action.DEFER, (e.retryAfter() != null) ? e.retryAfter() : DEFAULT_RETRY_AFTER,
							false);
				}
				int attempts = attemptsSoFar + 1;
				if (attempts >= MAX_ATTEMPTS) {
					yield new Decision(Action.FAIL, null, true);
				}
				yield new Decision(Action.RETRY, BACKOFF.get(attempts - 1), true);
			}
		};
	}

}
