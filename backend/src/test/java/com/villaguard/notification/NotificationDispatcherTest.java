package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.support.MutableClock;
import com.villaguard.telegram.TelegramApiException;
import com.villaguard.telegram.TelegramApiException.Kind;
import com.villaguard.telegram.TelegramClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * 발송 작업자 한 번 실행(runOnce)의 순서·간격·쉬기. DB 쪽은 NotificationDispatchDbTest.
 */
@ExtendWith(OutputCaptureExtension.class)
class NotificationDispatcherTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 5, 23, 45, 0);

	private static final LocalDateTime TOKEN = NOW.plusMinutes(2);

	private static final long CHAT_A = 920100003L;

	private static final long CHAT_B = 920100004L;

	private final NotificationSendService service = mock(NotificationSendService.class);

	private final TelegramClient client = mock(TelegramClient.class);

	private final MutableClock clock = new MutableClock(NOW);

	/** 실제로 기다리지 않고 기다린 시간만 기록하고 시계를 그만큼 보낸다 */
	private final List<Duration> sleeps = new ArrayList<>();

	private NotificationDispatcher dispatcher;

	@BeforeEach
	void setUp() {
		this.dispatcher = new NotificationDispatcher(this.service, this.client,
				new NotificationMessageFormatter("http://localhost:5173"), this.clock, (duration) -> {
					this.sleeps.add(duration);
					this.clock.advance(duration);
				});
	}

	private static DispatchItem item(long id, long chatId) {
		return new DispatchItem(id, NotificationType.RESIDENT_INTRUSION, TOKEN, chatId, 0,
				"e0000000-0000-4000-8000-00000000000" + id, EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, "201호 현관",
				NOW.minusSeconds(30));
	}

	private void claims(DispatchItem... items) {
		List<Long> ids = new ArrayList<>();
		for (DispatchItem item : items) {
			ids.add(item.id());
			given(this.service.prepare(item.id(), TOKEN)).willReturn(Optional.of(item));
		}
		given(this.service.claim(anyInt())).willReturn(new ClaimedBatch(ids, TOKEN), new ClaimedBatch(List.of(), null));
	}

	/** 실행할 때마다 그 시각 기준으로 새로 예약한 행 하나를 돌려준다 (시계를 몇 분씩 넘기는 테스트용) */
	private void claimsFreshEachRun(long id, long chatId) {
		given(this.service.claim(anyInt()))
			.willAnswer((invocation) -> new ClaimedBatch(List.of(id), this.clock.nowKst().plusMinutes(2)));
		given(this.service.prepare(eq(id), any())).willAnswer((invocation) -> {
			LocalDateTime token = invocation.getArgument(1);
			return Optional.of(new DispatchItem(id, NotificationType.RESIDENT_INTRUSION, token, chatId, 0,
					"e0000000-0000-4000-8000-00000000000" + id, EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT,
					"201호 현관", NOW.minusSeconds(30)));
		});
	}

	@Test
	@DisplayName("다른 채팅끼리는 50ms 간격으로 보내고 결과를 SENT로 기록")
	void sendGap() {
		claims(item(1, CHAT_A), item(2, CHAT_B));

		this.dispatcher.runOnce();

		then(this.client).should().sendMessage(eq(CHAT_A), anyString());
		then(this.client).should().sendMessage(eq(CHAT_B), anyString());
		assertThat(this.sleeps).containsExactly(Duration.ofMillis(50));
		then(this.service).should().recordSent(1L, TOKEN, NOW);
		then(this.service).should().recordSent(2L, TOKEN, NOW.plusNanos(50_000_000));
	}

	@Test
	@DisplayName("같은 채팅은 1초 간격")
	void sameChatGap() {
		claims(item(1, CHAT_A), item(2, CHAT_A));

		this.dispatcher.runOnce();

		assertThat(this.sleeps).containsExactly(Duration.ofSeconds(1));
		then(this.client).should(times(2)).sendMessage(eq(CHAT_A), anyString());
	}

	@Test
	@DisplayName("1초가 이미 지났으면 같은 채팅이어도 50ms만 기다림 (다음 실행에서)")
	void sameChatAfterASecond() {
		claims(item(1, CHAT_A));
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(2));
		claims(item(2, CHAT_A));

		this.dispatcher.runOnce();

		assertThat(this.sleeps).isEmpty();
	}

	@Test
	@DisplayName("발송 직전 확인에서 빠진 행(해제 등)은 보내지 않고 다음으로")
	void preparedEmptyIsSkipped() {
		claims(item(1, CHAT_A), item(2, CHAT_B));
		given(this.service.prepare(1L, TOKEN)).willReturn(Optional.empty());

		this.dispatcher.runOnce();

		then(this.client).should(never()).sendMessage(eq(CHAT_A), anyString());
		then(this.client).should().sendMessage(eq(CHAT_B), anyString());
	}

	@Test
	@DisplayName("문구는 보내기 직전 시각으로 만든다 (기다린 뒤 시각)")
	void messageUsesSendTime() {
		DispatchItem first = item(1, CHAT_A);
		DispatchItem second = new DispatchItem(2L, NotificationType.RESIDENT_INTRUSION, TOKEN, CHAT_A, 0,
				"e0000000-0000-4000-8000-000000000002", EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, "201호 현관",
				NOW.minusSeconds(59));
		claims(first, second);

		this.dispatcher.runOnce();

		// 둘째는 같은 채팅이라 1초 기다린 뒤 보냄 → 59초 + 1초 = 1분
		then(this.client).should().sendMessage(eq(CHAT_A), contains("(1분 전)"));
	}

	@Test
	@DisplayName("설정 문제(401·404): 그 행은 쉬는 시각 + 1초(맨 뒤), 남은 행은 1분 뒤로 미루고 1분 동안은 가져오지 않음")
	void configPausesDispatcher() {
		claims(item(1, CHAT_A), item(2, CHAT_B), item(3, CHAT_B));
		willThrow(new TelegramApiException(Kind.CONFIG, 401, null, "텔레그램 sendMessage 실패 (401): Unauthorized"))
			.given(this.client)
			.sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		then(this.service).should()
			.recordRetry(1L, TOKEN, NOW.plusMinutes(1).plusSeconds(1), "텔레그램 sendMessage 실패 (401): Unauthorized");
		then(this.service).should().deferAll(List.of(2L, 3L), TOKEN, NOW.plusMinutes(1));
		then(this.client).should(never()).sendMessage(eq(CHAT_B), anyString());

		this.clock.advance(Duration.ofSeconds(59));
		this.dispatcher.runOnce();
		then(this.service).should(times(1)).claim(anyInt());

		this.clock.advance(Duration.ofSeconds(1));
		this.dispatcher.runOnce();
		then(this.service).should(times(2)).claim(anyInt());
	}

	@Test
	@DisplayName("429: retry_after만큼 미루고 그동안 가져오지 않음")
	void tooManyRequestsPauses() {
		claims(item(1, CHAT_A), item(2, CHAT_B));
		willThrow(new TelegramApiException(Kind.TRANSIENT, 429, Duration.ofSeconds(12), "텔레그램 sendMessage 실패 (429)"))
			.given(this.client)
			.sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		then(this.service).should().recordRetry(eq(1L), eq(TOKEN), eq(NOW.plusSeconds(13)), anyString());
		then(this.service).should().deferAll(List.of(2L), TOKEN, NOW.plusSeconds(12));
		this.clock.advance(Duration.ofSeconds(11));
		this.dispatcher.runOnce();
		then(this.service).should(times(1)).claim(anyInt());
	}

	@Test
	@DisplayName("최종 실패(403)는 그 행만 실패로 기록하고 나머지는 계속 보냄. 로그에 chat_id 없음")
	void permanentContinues(CapturedOutput output) {
		claims(item(1, CHAT_A), item(2, CHAT_B));
		willThrow(new TelegramApiException(Kind.PERMANENT, 403, null,
				"텔레그램 sendMessage 실패 (403): Forbidden: bot was blocked by the user"))
			.given(this.client)
			.sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		then(this.service).should()
			.recordFailed(1L, TOKEN, "봇 차단: 텔레그램 sendMessage 실패 (403): Forbidden: bot was blocked by the user");
		then(this.client).should().sendMessage(eq(CHAT_B), anyString());
		then(this.service).should(never()).deferAll(any(), any(), any());
		assertThat(output).contains("id=1").doesNotContain(String.valueOf(CHAT_A));
	}

	@Test
	@DisplayName("502 같은 일시적 실패는 장애로 보고 작업자가 30초 쉰다. 그 행은 PENDING으로 맨 뒤, 남은 행은 30초 뒤로")
	void outagePausesDispatcher() {
		claims(item(1, CHAT_A), item(2, CHAT_B));
		willThrow(new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502): HTTP 502"))
			.given(this.client)
			.sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		then(this.service).should()
			.recordRetry(1L, TOKEN, NOW.plusSeconds(31), "텔레그램 sendMessage 실패 (502): HTTP 502");
		then(this.service).should(never()).recordFailed(anyLong(), any(), any());
		then(this.service).should().deferAll(List.of(2L), TOKEN, NOW.plusSeconds(30));
		then(this.client).should(never()).sendMessage(eq(CHAT_B), anyString());

		this.clock.advance(Duration.ofSeconds(29));
		this.dispatcher.runOnce();
		then(this.service).should(times(1)).claim(anyInt());
	}

	@Test
	@DisplayName("장애가 이어지면 쉬는 시간이 30초 → 1분 → 2분 → 5분, 그 뒤는 5분 유지")
	void outagePauseGrows() {
		claimsFreshEachRun(1L, CHAT_A);
		willThrow(new TelegramApiException(Kind.TRANSIENT, null, null, "텔레그램 sendMessage 실패 (네트워크)"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		List<Duration> pauses = new ArrayList<>();
		ArgumentCaptor<LocalDateTime> next = ArgumentCaptor.forClass(LocalDateTime.class);
		for (int i = 0; i < 6; i++) {
			LocalDateTime failedAt = this.clock.nowKst();
			this.dispatcher.runOnce();
			then(this.service).should(times(i + 1)).recordRetry(eq(1L), any(), next.capture(), anyString());
			Duration pause = Duration.between(failedAt, next.getValue()).minusSeconds(1);
			pauses.add(pause);
			this.clock.advance(pause.plusSeconds(1));
		}

		assertThat(pauses).containsExactly(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2),
				Duration.ofMinutes(5), Duration.ofMinutes(5), Duration.ofMinutes(5));
	}

	@Test
	@DisplayName("한 건이라도 성공하면 쉬는 시간은 처음(30초)으로. '다시 정상' 로그는 한 번")
	void successResetsOutage(CapturedOutput output) {
		claimsFreshEachRun(1L, CHAT_A);
		TelegramApiException outage = new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502)");
		willThrow(outage).willThrow(outage).willDoNothing().willThrow(outage).given(this.client)
			.sendMessage(anyLong(), anyString());

		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(31));
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(61));
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(2));
		LocalDateTime failedAt = this.clock.nowKst();
		this.dispatcher.runOnce();

		then(this.service).should()
			.recordRetry(eq(1L), any(), eq(failedAt.plusSeconds(31)), eq("텔레그램 sendMessage 실패 (502)"));
		assertThat(output.getOut().split(NotificationDispatcher.RECOVERED_LOG, -1)).hasSize(2);
	}

	@Test
	@DisplayName("같은 장애는 쉼 시작 로그를 한 번만 남기고, 재시도로 미룰 때마다 알림 id·시도 횟수·쉬는 시간·다음 시도를 WARN으로 남긴다")
	void outageLoggedOnceAndEachRetry(CapturedOutput output) {
		claimsFreshEachRun(1L, CHAT_A);
		willThrow(new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502): 장애중"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		for (int i = 0; i < 5; i++) {
			this.dispatcher.runOnce();
			this.clock.advance(Duration.ofMinutes(6));
		}

		assertThat(output.getOut().split("장애중", -1)).hasSize(2);
		assertThat(output.getOut().split("알림 발송 다시 미룸", -1)).hasSize(6);
		assertThat(output).contains("알림 발송 다시 미룸 id=1 attempt=1 TRANSIENT(502), 30초 쉼, 다음 시도 2026-11-05T23:45:31 (연속 장애 1번째)")
			.contains("(연속 장애 5번째)")
			.doesNotContain(String.valueOf(CHAT_A));
	}

	@Test
	@DisplayName("429로 미룰 때는 연속 장애 횟수를 붙이지 않는다")
	void tooManyRequestsRetryLog(CapturedOutput output) {
		claims(item(1, CHAT_A));
		willThrow(new TelegramApiException(Kind.TRANSIENT, 429, Duration.ofSeconds(12), "텔레그램 sendMessage 실패 (429)"))
			.given(this.client)
			.sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		assertThat(output).contains("알림 발송 다시 미룸 id=1 attempt=1 TRANSIENT(429), 12초 쉼, 다음 시도 2026-11-05T23:45:13")
			.doesNotContain("연속 장애");
	}

	@Test
	@DisplayName("발송에 성공하면 알림 id·종류·시도 횟수를 INFO로 남기고 chat_id는 남기지 않는다")
	void sentLogged(CapturedOutput output) {
		claims(item(1, CHAT_A));

		this.dispatcher.runOnce();

		assertThat(output).contains("INFO")
			.contains("알림 발송 완료 id=1 type=RESIDENT_INTRUSION attempt=1")
			.doesNotContain(String.valueOf(CHAT_A));
	}

	@Test
	@DisplayName("복구되면 '다시 정상' 로그에 장애 시간(처음 실패부터)과 실패 횟수를 같이 남긴다")
	void recoveryLogsDurationAndCount(CapturedOutput output) {
		claimsFreshEachRun(1L, CHAT_A);
		TelegramApiException outage = new TelegramApiException(Kind.TRANSIENT, null, null,
				"텔레그램 sendMessage 실패 (네트워크): HttpTimeoutException");
		willThrow(outage).willThrow(outage).willDoNothing().given(this.client).sendMessage(anyLong(), anyString());

		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(31));
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(61));
		this.dispatcher.runOnce();

		assertThat(output).contains(NotificationDispatcher.RECOVERED_LOG + " (장애 1분 32초, 실패 2번)");
	}

	@Test
	@DisplayName("재시도 기록이 예외로 실패해 장애 시각만 남았어도, 다음 성공에서 지워 다음 장애의 시간·횟수를 처음부터 센다")
	void staleTroubleClearedOnSuccess(CapturedOutput output) {
		claimsFreshEachRun(1L, CHAT_A);
		TelegramApiException outage = new TelegramApiException(Kind.TRANSIENT, null, null,
				"텔레그램 sendMessage 실패 (네트워크)");
		willThrow(outage).willDoNothing().willThrow(outage).willDoNothing().given(this.client)
			.sendMessage(anyLong(), anyString());
		given(this.service.recordRetry(anyLong(), any(), any(), any())).willThrow(new IllegalStateException("DB 오류"))
			.willReturn(1);

		// 실패했지만 재시도 기록이 예외로 끝남 → 쉼 시작 로그·'다시 정상' 대상이 아님
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(31));
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofMinutes(10));
		this.dispatcher.runOnce();
		this.clock.advance(Duration.ofSeconds(31));
		this.dispatcher.runOnce();

		assertThat(output.getOut().split(NotificationDispatcher.RECOVERED_LOG, -1)).hasSize(2);
		assertThat(output).contains(NotificationDispatcher.RECOVERED_LOG + " (장애 31초, 실패 1번)");
	}

	@Test
	@DisplayName("한 행에서 예상 못 한 예외가 나도 나머지는 계속 보내고, 그 행은 기록하지 않아 예약이 풀리면 다시 잡힘. 로그는 예외 종류만")
	void unexpectedErrorLeavesReservation(CapturedOutput output) {
		claims(item(1, CHAT_A), item(2, CHAT_B));
		willThrow(new IllegalStateException("chat 920100003 처리 중 오류")).given(this.client)
			.sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		then(this.service).should(never()).recordSent(eq(1L), any(), any());
		then(this.service).should(never()).recordFailed(eq(1L), any(), any());
		then(this.service).should(never()).recordRetry(eq(1L), any(), any(), any());
		then(this.service).should(never()).deferAll(any(), any(), any());
		then(this.client).should().sendMessage(eq(CHAT_B), anyString());
		then(this.service).should().recordSent(eq(2L), eq(TOKEN), any());
		assertThat(output).contains("id=1")
			.contains("IllegalStateException")
			.doesNotContain("처리 중 오류")
			.doesNotContain(String.valueOf(CHAT_A));
	}

	@Test
	@DisplayName("예약 만료 30초 전이 지난 행은 보내지 않고 남겨 둔다 (예약이 풀리면 다시 잡힘)")
	void reservationMargin() {
		claims(item(1, CHAT_A), item(2, CHAT_A));
		// 첫 행을 보내는 동안 시간이 1분 31초 흐름 → 예약 만료(2분)까지 29초
		willAnswer((invocation) -> {
			this.clock.advance(Duration.ofSeconds(91));
			return null;
		}).given(this.client).sendMessage(eq(CHAT_A), anyString());

		this.dispatcher.runOnce();

		then(this.service).should().prepare(1L, TOKEN);
		then(this.service).should(never()).prepare(2L, TOKEN);
	}

	@Test
	@DisplayName("가져온 행이 없으면 아무것도 하지 않음")
	void nothingToSend() {
		given(this.service.claim(anyInt())).willReturn(new ClaimedBatch(List.of(), null));

		this.dispatcher.runOnce();

		then(this.client).should(never()).sendMessage(anyLong(), anyString());
	}

}
