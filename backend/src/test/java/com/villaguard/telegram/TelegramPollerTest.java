package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.support.MutableClock;
import com.villaguard.telegram.TelegramApiException.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * long polling 반복 한 번(pollOnce)의 동작과 시작·정지. 텔레그램은 목.
 * offset은 메모리에만 둔다. 재시작하면 마지막 묶음이 다시 올 수 있지만 /start 처리가 같은 결과(ALREADY_LINKED)라 괜찮다.
 */
@ExtendWith(OutputCaptureExtension.class)
class TelegramPollerTest {

	private static final String TOKEN = "123456:test-only-token-abcdefghij";

	private final TelegramClient client = mock(TelegramClient.class);

	private final TelegramUpdateHandler handler = mock(TelegramUpdateHandler.class);

	private final MutableClock clock = new MutableClock(LocalDateTime.of(2026, 12, 10, 2, 42, 53));

	private final TelegramPoller poller = new TelegramPoller(this.client, this.handler, this.clock);

	private static TelegramUpdate update(long id) {
		return new TelegramUpdate(id, null);
	}

	@Test
	@DisplayName("처음에는 offset 없이, 다음에는 마지막 update_id + 1로 가져온다")
	void offsetAdvances() {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS))
			.willReturn(List.of(update(101), update(102)));
		given(this.client.getUpdates(103L, TelegramPoller.POLL_TIMEOUT_SECONDS)).willReturn(List.of());

		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ZERO);
		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ZERO);

		then(this.handler).should().handle(update(101));
		then(this.handler).should().handle(update(102));
		then(this.client).should().getUpdates(103L, TelegramPoller.POLL_TIMEOUT_SECONDS);
	}

	@Test
	@DisplayName("한 메시지 처리에서 예외가 나도 나머지를 처리하고 offset은 넘긴다 (같은 메시지에서 멈추지 않게)")
	void handlerFailureSkipsMessage(CapturedOutput output) {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS))
			.willReturn(List.of(update(101), update(102)));
		willThrow(new IllegalStateException("DB 오류")).given(this.handler).handle(update(101));

		this.poller.pollOnce();
		this.poller.pollOnce();

		then(this.handler).should().handle(update(102));
		then(this.client).should().getUpdates(103L, TelegramPoller.POLL_TIMEOUT_SECONDS);
		assertThat(output).contains("update_id=101");
	}

	@Test
	@DisplayName("401·404(설정 문제)면 1분 쉬고 offset은 그대로")
	void configErrorPausesOneMinute() {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS))
			.willThrow(new TelegramApiException(Kind.CONFIG, 401, null, "텔레그램 getUpdates 실패 (401): Unauthorized"));

		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofMinutes(1));
		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofMinutes(1));

		then(this.client).should(times(2)).getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS);
	}

	@Test
	@DisplayName("409(다른 곳에서 같은 토큰으로 polling)면 경고 후 30초. 같은 경고는 반복해서 남기지 않음, 토큰 없음")
	void conflictWarnsOnceAndPauses(CapturedOutput output) {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS)).willThrow(new TelegramApiException(
				Kind.CONFLICT, 409, null, "텔레그램 getUpdates 실패 (409): Conflict: terminated by other getUpdates request"));

		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofSeconds(30));
		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofSeconds(30));
		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofSeconds(30));

		assertThat(output.getOut().split("terminated by other getUpdates request", -1)).hasSize(2);
		assertThat(output).contains("WARN").doesNotContain(TOKEN);
	}

	@Test
	@DisplayName("문제가 풀리면 정상으로 돌아왔다고 한 번 남기고, 같은 문제가 다시 나면 다시 남긴다")
	void recoveryLogged(CapturedOutput output) {
		TelegramApiException conflict = new TelegramApiException(Kind.CONFLICT, 409, null,
				"텔레그램 getUpdates 실패 (409): Conflict");
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS)).willThrow(conflict)
			.willReturn(List.of())
			.willThrow(conflict);

		this.poller.pollOnce();
		this.poller.pollOnce();
		this.poller.pollOnce();

		assertThat(output.getOut().split("Conflict", -1)).hasSize(3);
		assertThat(output).contains(TelegramPoller.RECOVERED_LOG);
	}

	@Test
	@DisplayName("같은 실패가 이어지면 5분마다 실패 횟수와 지난 시간을 WARN으로 요약한다. 토큰 없음")
	void ongoingFailureSummarizedEveryFiveMinutes(CapturedOutput output) {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS)).willThrow(new TelegramApiException(
				Kind.TRANSIENT, null, null, "텔레그램 getUpdates 실패 (네트워크): HttpTimeoutException"));

		// 시간 초과 35초 + 쉼 5초 = 40초마다 실패. 0초 ~ 5분 20초에 9번
		for (int i = 0; i < 9; i++) {
			this.poller.pollOnce();
			this.clock.advance(Duration.ofSeconds(40));
		}

		assertThat(output.getOut().split("텔레그램 polling 실패 계속", -1)).hasSize(2);
		assertThat(output).contains("텔레그램 polling 실패 계속 (9번, 5분 20초째)")
			.contains("WARN")
			.doesNotContain(TOKEN);
	}

	@Test
	@DisplayName("5분이 안 되면 실패 요약을 남기지 않는다")
	void noSummaryBeforeFiveMinutes(CapturedOutput output) {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS)).willThrow(
				new TelegramApiException(Kind.TRANSIENT, null, null, "텔레그램 getUpdates 실패 (네트워크)"));

		for (int i = 0; i < 8; i++) {
			this.poller.pollOnce();
			this.clock.advance(Duration.ofSeconds(37));
		}

		assertThat(output).doesNotContain("텔레그램 polling 실패 계속");
	}

	@Test
	@DisplayName("복구되면 '다시 정상' 로그에 장애 시간(처음 실패부터)과 실패 횟수를 같이 남긴다")
	void recoveryLogsDurationAndCount(CapturedOutput output) {
		TelegramApiException timeout = new TelegramApiException(Kind.TRANSIENT, null, null,
				"텔레그램 getUpdates 실패 (네트워크): HttpTimeoutException");
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS)).willThrow(timeout)
			.willThrow(timeout)
			.willThrow(timeout)
			.willReturn(List.of());

		for (int i = 0; i < 4; i++) {
			this.poller.pollOnce();
			this.clock.advance(Duration.ofSeconds(40));
		}

		assertThat(output).contains(TelegramPoller.RECOVERED_LOG + " (장애 2분, 실패 3번)");
	}

	@Test
	@DisplayName("복구한 뒤 다시 실패하면 횟수와 장애 시간을 처음부터 센다")
	void countsResetAfterRecovery(CapturedOutput output) {
		TelegramApiException timeout = new TelegramApiException(Kind.TRANSIENT, null, null,
				"텔레그램 getUpdates 실패 (네트워크)");
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS)).willThrow(timeout)
			.willThrow(timeout)
			.willReturn(List.of())
			.willThrow(timeout)
			.willReturn(List.of());

		for (int i = 0; i < 5; i++) {
			this.poller.pollOnce();
			this.clock.advance(Duration.ofSeconds(40));
		}

		assertThat(output).contains(TelegramPoller.RECOVERED_LOG + " (장애 1분 20초, 실패 2번)")
			.contains(TelegramPoller.RECOVERED_LOG + " (장애 40초, 실패 1번)");
	}

	@Test
	@DisplayName("네트워크·5xx는 5초, 429는 retry_after만큼 쉰다")
	void transientPauses() {
		given(this.client.getUpdates(null, TelegramPoller.POLL_TIMEOUT_SECONDS))
			.willThrow(new TelegramApiException(Kind.TRANSIENT, null, null, "텔레그램 getUpdates 실패 (네트워크)"))
			.willThrow(new TelegramApiException(Kind.TRANSIENT, 429, Duration.ofSeconds(12), "텔레그램 getUpdates 실패 (429)"));

		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofSeconds(5));
		assertThat(this.poller.pollOnce()).isEqualTo(Duration.ofSeconds(12));
	}

	@Test
	@DisplayName("시작하면 전용 스레드에서 반복하고, 정지하면 스레드가 끝난다")
	void startAndStop() throws Exception {
		given(this.client.getUpdates(any(), anyInt())).willAnswer((invocation) -> {
			// 실제 long polling처럼 잠깐 기다렸다가 빈 결과
			Thread.sleep(20);
			return List.of();
		});

		this.poller.start();
		assertThat(this.poller.isRunning()).isTrue();
		then(this.client).should(timeout(2000).atLeast(2)).getUpdates(any(), anyInt());

		this.poller.stop();

		assertThat(this.poller.isRunning()).isFalse();
		assertThat(this.poller.threadAlive()).isFalse();
	}

	@Test
	@DisplayName("쉬는 중(1분)에 정지해도 바로 끝난다")
	void stopWhilePausing() throws Exception {
		given(this.client.getUpdates(any(), anyInt()))
			.willThrow(new TelegramApiException(Kind.CONFIG, 404, null, "텔레그램 getUpdates 실패 (404): Not Found"));

		this.poller.start();
		then(this.client).should(timeout(2000)).getUpdates(any(), anyInt());
		long before = System.nanoTime();
		this.poller.stop();

		assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(5));
		assertThat(this.poller.threadAlive()).isFalse();
	}

}
