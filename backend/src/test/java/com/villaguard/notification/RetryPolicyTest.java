package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import com.villaguard.notification.RetryPolicy.Action;
import com.villaguard.notification.RetryPolicy.Decision;
import com.villaguard.telegram.TelegramApiException;
import com.villaguard.telegram.TelegramApiException.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 발송 실패 처리 (tables.md 3.13 상태 전이). 일시적 실패는 알림 하나의 실패가 아니라 텔레그램 쪽 장애로 보고 작업자 전체가 쉰다.
 * 알림이 FAILED가 되는 것은 최종 실패(400·403)뿐이다 (그 밖에 연결 해제·24시간 지남은 발송 직전 확인에서).
 */
class RetryPolicyTest {

	private static TelegramApiException error(Kind kind, Integer status, Duration retryAfter) {
		return new TelegramApiException(kind, status, retryAfter, "텔레그램 sendMessage 실패");
	}

	@Test
	@DisplayName("일시적 실패(네트워크·5xx): 연속 장애 횟수에 따라 30초·1분·2분·5분 쉬고, 그 뒤는 5분 유지. FAILED가 되지 않음")
	void outagePauses() {
		TelegramApiException e = error(Kind.TRANSIENT, 502, null);

		assertThat(RetryPolicy.decide(e, 1)).isEqualTo(new Decision(Action.DEFER, Duration.ofSeconds(30)));
		assertThat(RetryPolicy.decide(e, 2)).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(1)));
		assertThat(RetryPolicy.decide(e, 3)).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(2)));
		assertThat(RetryPolicy.decide(e, 4)).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(5)));
		assertThat(RetryPolicy.decide(e, 5)).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(5)));
		assertThat(RetryPolicy.decide(e, 100)).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(5)));
		assertThat(RetryPolicy.decide(error(Kind.TRANSIENT, null, null), 1).pausesDispatcher()).isTrue();
	}

	@Test
	@DisplayName("장애인지: 네트워크·5xx와 발송 중 409는 장애, 429·설정 문제·최종 실패는 아님")
	void isOutage() {
		assertThat(RetryPolicy.isOutage(error(Kind.TRANSIENT, null, null))).isTrue();
		assertThat(RetryPolicy.isOutage(error(Kind.TRANSIENT, 503, null))).isTrue();
		assertThat(RetryPolicy.isOutage(error(Kind.CONFLICT, 409, null))).isTrue();
		assertThat(RetryPolicy.isOutage(error(Kind.TRANSIENT, 429, Duration.ofSeconds(3)))).isFalse();
		assertThat(RetryPolicy.isOutage(error(Kind.CONFIG, 401, null))).isFalse();
		assertThat(RetryPolicy.isOutage(error(Kind.PERMANENT, 403, null))).isFalse();
	}

	@Test
	@DisplayName("발송 중 409도 장애와 같은 단계로 쉰다")
	void conflictIsOutage() {
		assertThat(RetryPolicy.decide(error(Kind.CONFLICT, 409, null), 2))
			.isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(1)));
	}

	@Test
	@DisplayName("429는 retry_after만큼 쉰다 (연속 장애 횟수와 관계없음)")
	void tooManyRequests() {
		assertThat(RetryPolicy.decide(error(Kind.TRANSIENT, 429, Duration.ofSeconds(12)), 0))
			.isEqualTo(new Decision(Action.DEFER, Duration.ofSeconds(12)));
	}

	@Test
	@DisplayName("429에 retry_after가 없으면 5초")
	void tooManyRequestsWithoutRetryAfter() {
		assertThat(RetryPolicy.decide(error(Kind.TRANSIENT, 429, null), 0))
			.isEqualTo(new Decision(Action.DEFER, Duration.ofSeconds(5)));
	}

	@Test
	@DisplayName("설정 문제(401·404): 1분 쉰다")
	void config() {
		Decision decision = RetryPolicy.decide(error(Kind.CONFIG, 401, null), 3);

		assertThat(decision).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(1)));
		assertThat(decision.pausesDispatcher()).isTrue();
	}

	@Test
	@DisplayName("최종 실패(400·403 봇 차단): 바로 FAILED, 작업자는 쉬지 않음")
	void permanent() {
		Decision decision = RetryPolicy.decide(error(Kind.PERMANENT, 403, null), 0);

		assertThat(decision).isEqualTo(new Decision(Action.FAIL, null));
		assertThat(decision.pausesDispatcher()).isFalse();
	}

}
