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
 * 발송 실패 처리 (tables.md 3.13 상태 전이). attempt_count는 텔레그램에 실제로 보내 본 횟수(CONFIG·429 제외).
 */
class RetryPolicyTest {

	private static TelegramApiException error(Kind kind, Integer status, Duration retryAfter) {
		return new TelegramApiException(kind, status, retryAfter, "텔레그램 sendMessage 실패");
	}

	@Test
	@DisplayName("일시적 실패: 1~4번째는 30초·1분·2분·5분 뒤 다시, 횟수를 센다")
	void transientBackoff() {
		TelegramApiException e = error(Kind.TRANSIENT, 502, null);

		assertThat(RetryPolicy.decide(e, 0)).isEqualTo(new Decision(Action.RETRY, Duration.ofSeconds(30), true));
		assertThat(RetryPolicy.decide(e, 1)).isEqualTo(new Decision(Action.RETRY, Duration.ofMinutes(1), true));
		assertThat(RetryPolicy.decide(e, 2)).isEqualTo(new Decision(Action.RETRY, Duration.ofMinutes(2), true));
		assertThat(RetryPolicy.decide(e, 3)).isEqualTo(new Decision(Action.RETRY, Duration.ofMinutes(5), true));
	}

	@Test
	@DisplayName("일시적 실패 5번째는 FAILED (최대 5회)")
	void transientGivesUpAtFifth() {
		assertThat(RetryPolicy.decide(error(Kind.TRANSIENT, null, null), 4))
			.isEqualTo(new Decision(Action.FAIL, null, true));
	}

	@Test
	@DisplayName("429는 retry_after 뒤로 미루고 횟수를 세지 않는다. 작업자 전체도 쉰다")
	void tooManyRequests() {
		Decision decision = RetryPolicy.decide(error(Kind.TRANSIENT, 429, Duration.ofSeconds(12)), 4);

		assertThat(decision).isEqualTo(new Decision(Action.DEFER, Duration.ofSeconds(12), false));
		assertThat(decision.pausesDispatcher()).isTrue();
	}

	@Test
	@DisplayName("429에 retry_after가 없으면 5초")
	void tooManyRequestsWithoutRetryAfter() {
		assertThat(RetryPolicy.decide(error(Kind.TRANSIENT, 429, null), 0))
			.isEqualTo(new Decision(Action.DEFER, Duration.ofSeconds(5), false));
	}

	@Test
	@DisplayName("설정 문제(401·404): PENDING 유지, 1분 뒤, 횟수를 세지 않는다. 작업자 전체도 쉰다")
	void config() {
		Decision decision = RetryPolicy.decide(error(Kind.CONFIG, 401, null), 2);

		assertThat(decision).isEqualTo(new Decision(Action.DEFER, Duration.ofMinutes(1), false));
		assertThat(decision.pausesDispatcher()).isTrue();
	}

	@Test
	@DisplayName("최종 실패(400·403 봇 차단): 바로 FAILED, 횟수는 센다. 작업자는 쉬지 않음")
	void permanent() {
		Decision decision = RetryPolicy.decide(error(Kind.PERMANENT, 403, null), 0);

		assertThat(decision).isEqualTo(new Decision(Action.FAIL, null, true));
		assertThat(decision.pausesDispatcher()).isFalse();
	}

	@Test
	@DisplayName("발송 중 409는 일시적 실패와 같이 다시 시도")
	void conflictIsRetried() {
		assertThat(RetryPolicy.decide(error(Kind.CONFLICT, 409, null), 0))
			.isEqualTo(new Decision(Action.RETRY, Duration.ofSeconds(30), true));
	}

}
