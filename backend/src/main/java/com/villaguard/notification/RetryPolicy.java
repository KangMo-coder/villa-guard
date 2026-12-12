package com.villaguard.notification;

import java.time.Duration;
import java.util.List;

import com.villaguard.telegram.TelegramApiException;

/**
 * 발송 실패 뒤 할 일 (tables.md 3.13 상태 전이).
 * <ul>
 * <li>일시적 실패(네트워크·5xx, 발송 중 409): 알림 하나의 실패가 아니라 텔레그램 쪽 장애로 본다. 알림은 PENDING 그대로 두고
 * 작업자 전체가 연속 장애 횟수에 따라 30초·1분·2분·5분 쉰다(그 뒤는 5분 유지). 한 건이라도 성공하면 처음으로
 * (연속 장애 횟수는 NotificationDispatcher가 센다)</li>
 * <li>429: retry_after(없으면 5초)만큼 작업자 전체가 쉰다</li>
 * <li>설정 문제(401·404): 1분 쉰다. 토큰을 고치면 쌓인 알림이 늦게라도 나간다(D-10 v2.13)</li>
 * <li>최종 실패(400·403 봇 차단 등): 그 알림만 FAILED. 403이어도 연결은 자동으로 해제하지 않는다</li>
 * </ul>
 * 시도 횟수로 FAILED가 되는 규칙은 없다. 오래 못 보낸 알림은 발송 직전 확인에서 24시간 기준(주민 알림은 감지 시각, 운영자 알림은 만든 시각부터)으로 정리한다(NotificationSendService).
 */
public final class RetryPolicy {

	/** 연속 장애 1·2·3·4번째의 쉬는 시간. 5번째부터는 마지막 값 */
	static final List<Duration> OUTAGE_PAUSES = List.of(Duration.ofSeconds(30), Duration.ofMinutes(1),
			Duration.ofMinutes(2), Duration.ofMinutes(5));

	static final Duration CONFIG_PAUSE = Duration.ofMinutes(1);

	static final Duration DEFAULT_RETRY_AFTER = Duration.ofSeconds(5);

	private static final int TOO_MANY_REQUESTS = 429;

	public enum Action {

		/** 그 알림만 FAILED. 작업자는 계속 보낸다 */
		FAIL,
		/** 알림은 PENDING 그대로. 작업자 전체가 delay만큼 쉰다 */
		DEFER

	}

	/**
	 * @param action 할 일
	 * @param delay 작업자가 쉴 시간 (FAIL이면 null)
	 */
	public record Decision(Action action, Duration delay) {

		/** 작업자 전체가 delay만큼 쉬어야 하는지 */
		public boolean pausesDispatcher() {
			return this.action == Action.DEFER;
		}

	}

	private RetryPolicy() {
	}

	/** 텔레그램 쪽 장애로 보는 실패인지 (네트워크·5xx, 발송 중 409). 연속 장애 횟수를 셀 때 쓴다 */
	public static boolean isOutage(TelegramApiException e) {
		return switch (e.kind()) {
			case TRANSIENT -> !isTooManyRequests(e);
			case CONFLICT -> true;
			case CONFIG, PERMANENT -> false;
		};
	}

	/**
	 * @param e 발송 실패
	 * @param consecutiveOutages 이번 실패까지 포함한 연속 장애 횟수 (장애가 아니면 쓰지 않음)
	 */
	public static Decision decide(TelegramApiException e, int consecutiveOutages) {
		if (isOutage(e)) {
			int index = Math.min(Math.max(consecutiveOutages, 1), OUTAGE_PAUSES.size()) - 1;
			return new Decision(Action.DEFER, OUTAGE_PAUSES.get(index));
		}
		return switch (e.kind()) {
			case CONFIG -> new Decision(Action.DEFER, CONFIG_PAUSE);
			case PERMANENT -> new Decision(Action.FAIL, null);
			// 장애가 아닌 TRANSIENT는 429뿐
			case TRANSIENT, CONFLICT ->
				new Decision(Action.DEFER, (e.retryAfter() != null) ? e.retryAfter() : DEFAULT_RETRY_AFTER);
		};
	}

	private static boolean isTooManyRequests(TelegramApiException e) {
		return e.httpStatus() != null && e.httpStatus() == TOO_MANY_REQUESTS;
	}

}
