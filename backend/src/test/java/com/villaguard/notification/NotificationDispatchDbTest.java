package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.support.MutableClock;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.telegram.TelegramApiException;
import com.villaguard.telegram.TelegramApiException.Kind;
import com.villaguard.telegram.TelegramClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 발송 작업자가 실제 MySQL에서 알림 행을 가져오고(FOR UPDATE SKIP LOCKED) 예약·결과를 기록하는지 (tables.md 3.13).
 * 텔레그램은 목, 시계는 고정({@link MutableClock}). 기다림은 시계만 앞으로 보낸다.
 * <p>
 * 커밋해야 잠금과 예약이 보이므로 롤백하지 않는다. 테스트 이벤트 id는 {@link #PREFIX}로 시작하고, 끝나면 그 이벤트의 알림·이벤트를
 * 지우고 시드 사용자의 텔레그램 연결을 되돌린다(값이 있는 행만, WorkerApiDbTestSupport와 같은 방식).
 */
@Testcontainers(disabledWithoutDocker = true)
class NotificationDispatchDbTest extends MySqlTestSupport {

	private static final String PREFIX = "b0000000-0000-4000-8000-";

	/** 소수점 아래가 있는 시각: DATETIME(초)에 넣으면 반올림되므로 예약 시각을 잘라 쓰는지 확인한다 */
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 5, 23, 45, 0, 789_000_000);

	private static final LocalDateTime NOW_SECONDS = NOW.truncatedTo(ChronoUnit.SECONDS);

	/** 시드 주민 id → 테스트에서 연결할 chat_id */
	private static final Map<Long, Long> CHATS = Map.of(2L, 920100002L, 3L, 920100003L, 4L, 920100004L, 5L,
			920100005L);

	private static final String TOKEN = "123456:test-only-token-abcdefghij";

	/** 운영자 알림 수신처 (테스트 값, 운영자 알림 행에 복사된 설정값) */
	private static final long OPERATOR_CHAT = -100900000001L;

	/** 카메라 중단 알림 행 표시. 이벤트가 없어 PREFIX로 지울 수 없으므로 이 키로 지운다 */
	private static final String CAMERA_DOWN_KEY = "test-dispatch-camera-down";

	@TestConfiguration
	static class FixedClock {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(NOW);
		}

	}

	@Autowired
	private NotificationSendService service;

	@Autowired
	private MutableClock clock;

	@Autowired
	private JdbcTemplate jdbc;

	private final TelegramClient client = mock(TelegramClient.class);

	private int eventSeq;

	private NotificationDispatcher newDispatcher() {
		return new NotificationDispatcher(this.service, this.client,
				new NotificationMessageFormatter("http://localhost:5173"), this.clock,
				(duration) -> this.clock.advance(duration));
	}

	@BeforeEach
	void setUp() {
		cleanUp();
		// 이 테스트가 시드나 다른 테스트의 알림을 가져가 SENT로 바꾸지 않게, 테스트 이벤트가 아닌 PENDING이 있으면 바로 멈춘다
		assertThat(this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM notification WHERE status = 'PENDING' AND (event_id IS NULL OR event_id NOT LIKE ?)",
				Integer.class, PREFIX + "%"))
			.as("테스트 이벤트(%s)가 아닌 PENDING 알림이 있음", PREFIX)
			.isZero();
		this.clock.set(NOW);
		CHATS.forEach((userId, chatId) -> this.jdbc
			.update("UPDATE users SET telegram_chat_id = ?, telegram_linked_at = NOW() WHERE id = ?", chatId, userId));
	}

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM notification WHERE event_id LIKE ? OR dedup_key = ?", PREFIX + "%",
				CAMERA_DOWN_KEY);
		this.jdbc.update("DELETE FROM event WHERE id LIKE ?", PREFIX + "%");
		this.jdbc.update("""
				UPDATE users SET telegram_chat_id = NULL, telegram_linked_at = NULL
				WHERE telegram_chat_id IS NOT NULL OR telegram_linked_at IS NOT NULL
				""");
	}

	/** zone-201-door SUSPECT·침입 시도 이벤트. started_at은 지금보다 ago 전 */
	private String event(Duration ago) {
		String id = PREFIX + "%012d".formatted(++this.eventSeq);
		LocalDateTime startedAt = NOW_SECONDS.minus(ago);
		this.jdbc.update("""
				INSERT INTO event (id, camera_id, zone_id, level, action, started_at, received_at, confidence, model_version)
				VALUES (?, 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', ?, ?, 0.900, 'test')""", id,
				startedAt, startedAt.plusSeconds(1));
		return id;
	}

	/**
	 * PENDING 주민 알림 행. chat_id는 그 주민의 현재 연결 값을 복사(BE-4와 같음).
	 * created_at은 테스트 시계 기준 1분 전으로 넣는다 (DB 기본값은 실제 현재 시각이라 테스트 시계와 맞지 않음)
	 */
	private long pending(String eventId, long userId, LocalDateTime nextAttemptAt) {
		return pending(eventId, userId, nextAttemptAt, NOW_SECONDS.minusMinutes(1));
	}

	private long pending(String eventId, long userId, LocalDateTime nextAttemptAt, LocalDateTime createdAt) {
		return pending(eventId, userId, nextAttemptAt, createdAt, "SUSPECT");
	}

	/** level은 알림 작업을 만든 때의 등급(notification.level). null이면 V2를 모르는 이전 버전 앱이 만든 행과 같다 */
	private long pending(String eventId, long userId, LocalDateTime nextAttemptAt, LocalDateTime createdAt,
			String level) {
		String dedupKey = "RESIDENT_INTRUSION:" + eventId + ":" + userId + ((level != null) ? ":" + level : "");
		this.jdbc.update("""
				INSERT INTO notification (type, level, event_id, recipient_user_id, chat_id, next_attempt_at, dedup_key, created_at)
				VALUES ('RESIDENT_INTRUSION', ?, ?, ?, ?, ?, ?, ?)""", level, eventId, userId, CHATS.get(userId),
				nextAttemptAt, dedupKey, createdAt);
		return this.jdbc.queryForObject("SELECT id FROM notification WHERE dedup_key = ?", Long.class, dedupKey);
	}

	/** PENDING 운영자 실제 의심 응답 알림 행 (BE-16). 수신 사용자·등급 없음, chat_id는 만들 때의 설정값 */
	private long operatorPending(String eventId, LocalDateTime nextAttemptAt) {
		return operatorPending(eventId, nextAttemptAt, NOW_SECONDS.minusMinutes(1));
	}

	private long operatorPending(String eventId, LocalDateTime nextAttemptAt, LocalDateTime createdAt) {
		String dedupKey = "OPERATOR_SUSPICIOUS:" + eventId;
		this.jdbc.update("""
				INSERT INTO notification (type, event_id, chat_id, next_attempt_at, dedup_key, created_at)
				VALUES ('OPERATOR_SUSPICIOUS', ?, ?, ?, ?, ?)""", eventId, OPERATOR_CHAT, nextAttemptAt, dedupKey,
				createdAt);
		return this.jdbc.queryForObject("SELECT id FROM notification WHERE dedup_key = ?", Long.class, dedupKey);
	}

	/** 테스트 이벤트 알림 중 SENT 개수 */
	private int sentCount() {
		return this.jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE event_id LIKE ? AND status = 'SENT'",
				Integer.class, PREFIX + "%");
	}

	private long duePending(long userId) {
		return pending(event(Duration.ofSeconds(30)), userId, NOW_SECONDS.minusSeconds(1));
	}

	private Map<String, Object> row(long id) {
		return this.jdbc.queryForMap(
				"SELECT status, attempt_count, next_attempt_at, sent_at, last_error, chat_id FROM notification WHERE id = ?",
				id);
	}

	@Test
	@DisplayName("가져오기: 보낼 시각이 된 PENDING만, 미래 시각·SENT·FAILED는 빼고 next_attempt_at 순서로")
	void claimOnlyDuePending() {
		String eventId = event(Duration.ofMinutes(1));
		long later = pending(eventId, 2L, NOW_SECONDS.minusSeconds(1));
		long earlier = pending(eventId, 3L, NOW_SECONDS.minusMinutes(5));
		long future = pending(eventId, 4L, NOW_SECONDS.plusSeconds(10));
		long sent = pending(eventId, 5L, NOW_SECONDS.minusMinutes(1));
		this.jdbc.update("UPDATE notification SET status = 'SENT', sent_at = NOW() WHERE id = ?", sent);

		ClaimedBatch batch = this.service.claim(20);

		assertThat(batch.ids()).containsExactly(earlier, later);
		assertThat(row(future).get("next_attempt_at")).isEqualTo(NOW_SECONDS.plusSeconds(10));
	}

	@Test
	@DisplayName("예약: next_attempt_at을 지금(초 단위로 자름) + 2분으로, attempt_count는 그대로. DB 값과 예약 시각이 같다")
	void claimReservesWithColumnPrecision() {
		long id = duePending(3L);

		ClaimedBatch batch = this.service.claim(20);

		// 23:45:00.789 → 23:47:00 (반올림해서 23:47:01이 되지 않음)
		assertThat(batch.reservedUntil()).isEqualTo(LocalDateTime.of(2026, 11, 5, 23, 47, 0));
		assertThat(row(id)).containsEntry("next_attempt_at", batch.reservedUntil())
			.containsEntry("attempt_count", 0)
			.containsEntry("status", "PENDING");
	}

	@Test
	@DisplayName("성공: 예약 시각 조건으로 기록되어 실제로 SENT, sent_at(초 단위), 횟수 1")
	void sentIsRecorded() {
		long id = duePending(3L);

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(920100003L), contains("침입 의심 감지"));
		assertThat(row(id)).containsEntry("status", "SENT")
			.containsEntry("sent_at", NOW_SECONDS)
			.containsEntry("attempt_count", 1);
	}

	@Test
	@DisplayName("문구의 경과는 보내는 시각 기준: 3분 전에 감지한 이벤트는 (3분 전)")
	void messageElapsed() {
		pending(event(Duration.ofMinutes(3)), 3L, NOW_SECONDS.minusSeconds(1));

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(920100003L), contains("(3분 전)"));
	}

	@Test
	@DisplayName("제목은 알림 작업을 만든 때의 등급: 이벤트가 SUSPECT로 바뀐 뒤 나가는 CAUTION 알림은 '주의 상황 감지'이고 행동은 이벤트의 지금 값")
	void titleUsesNotificationLevel() {
		// 이벤트는 SUSPECT·침입 시도, 알림 행은 만든 때의 CAUTION (상향 전에 만든 알림이 상향 뒤에 나가는 경우)
		pending(event(Duration.ofSeconds(30)), 3L, NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusMinutes(1),
				"CAUTION");

		newDispatcher().runOnce();

		ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
		then(this.client).should().sendMessage(eq(920100003L), text.capture());
		assertThat(text.getValue()).startsWith("주의 상황 감지\n")
			.contains("행동: 침입 시도")
			.doesNotContain("침입 의심 감지");
	}

	@Test
	@DisplayName("level이 없는 행(이전 버전 앱이 만든 행)은 이벤트 등급으로 제목을 정한다")
	void titleFallsBackToEventLevel() {
		pending(event(Duration.ofSeconds(30)), 3L, NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusMinutes(1), null);

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(920100003L), contains("침입 의심 감지"));
	}

	@Test
	@DisplayName("발송 직전 확인: 연결 해제된 주민이면 보내지 않고 FAILED(연결 해제됨)")
	void unlinkedIsFailed() {
		long id = duePending(3L);
		this.jdbc.update("UPDATE users SET telegram_chat_id = NULL, telegram_linked_at = NULL WHERE id = 3");

		newDispatcher().runOnce();

		then(this.client).should(never()).sendMessage(anyLong(), anyString());
		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("last_error", NotificationSendService.UNLINKED_ERROR)
			.containsEntry("attempt_count", 0);
	}

	@Test
	@DisplayName("발송 직전 확인: chat_id가 바뀌었으면 새 값으로 보내고 행의 chat_id도 바꾼다")
	void changedChatIsRedirected() {
		long id = duePending(3L);
		this.jdbc.update("UPDATE users SET telegram_chat_id = 920100099 WHERE id = 3");

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(920100099L), anyString());
		then(this.client).should(never()).sendMessage(eq(920100003L), anyString());
		assertThat(row(id)).containsEntry("chat_id", 920100099L).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("일시적 실패(장애): PENDING, 횟수 1, 쉬는 시각(30초) + 1초 뒤로, last_error에 토큰·chat_id 없음")
	void outageKeepsPending() {
		long id = duePending(3L);
		willThrow(new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502): HTTP 502"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		newDispatcher().runOnce();

		Map<String, Object> row = row(id);
		assertThat(row).containsEntry("status", "PENDING")
			.containsEntry("attempt_count", 1)
			.containsEntry("next_attempt_at", NOW_SECONDS.plusSeconds(31))
			.containsEntry("last_error", "텔레그램 sendMessage 실패 (502): HTTP 502");
		assertThat((String) row.get("last_error")).doesNotContain("920100003").doesNotContain(TOKEN);
	}

	@Test
	@DisplayName("장애가 길어져 같은 행이 10번 실패해도 FAILED가 되지 않음 (횟수만 10)")
	void outageNeverFails() {
		long id = duePending(3L);
		willThrow(new TelegramApiException(Kind.TRANSIENT, null, null, "텔레그램 sendMessage 실패 (네트워크): HttpTimeoutException"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());
		NotificationDispatcher dispatcher = newDispatcher();

		for (int i = 0; i < 10; i++) {
			dispatcher.runOnce();
			// 가장 긴 쉬는 시간(5분) + 1초보다 길게
			this.clock.advance(Duration.ofMinutes(6));
		}

		assertThat(row(id)).containsEntry("status", "PENDING").containsEntry("attempt_count", 10);
	}

	@Test
	@DisplayName("장애가 풀리면 쌓인 알림이 모두 간다 (묶음 20개보다 많아도)")
	void backlogIsFlushedAfterOutage() {
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			String eventId = event(Duration.ofSeconds(30));
			for (long userId : CHATS.keySet()) {
				ids.add(pending(eventId, userId, NOW_SECONDS.minusSeconds(1)));
			}
		}
		TelegramApiException outage = new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502)");
		willThrow(outage).willThrow(outage).willThrow(outage).willDoNothing().given(this.client)
			.sendMessage(anyLong(), anyString());
		NotificationDispatcher dispatcher = newDispatcher();

		for (int i = 0; i < 20 && sentCount() < ids.size(); i++) {
			dispatcher.runOnce();
			this.clock.advance(Duration.ofMinutes(6));
		}

		assertThat(sentCount()).isEqualTo(ids.size());
		then(this.client).should(times(ids.size() + 3)).sendMessage(anyLong(), anyString());
	}

	@Test
	@DisplayName("실패한 행은 맨 뒤로: 장애가 풀린 다음 묶음에서 다른 행이 먼저 간다")
	void failedRowGoesLast() {
		String eventId = event(Duration.ofSeconds(30));
		long first = pending(eventId, 3L, NOW_SECONDS.minusSeconds(2));
		long second = pending(eventId, 4L, NOW_SECONDS.minusSeconds(1));
		willThrow(new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502)")).willDoNothing()
			.given(this.client)
			.sendMessage(anyLong(), anyString());
		NotificationDispatcher dispatcher = newDispatcher();

		dispatcher.runOnce();
		assertThat((LocalDateTime) row(first).get("next_attempt_at"))
			.isAfter((LocalDateTime) row(second).get("next_attempt_at"));
		this.clock.advance(Duration.ofSeconds(32));
		dispatcher.runOnce();

		InOrder order = inOrder(this.client);
		order.verify(this.client).sendMessage(eq(920100003L), anyString());
		order.verify(this.client).sendMessage(eq(920100004L), anyString());
		order.verify(this.client).sendMessage(eq(920100003L), anyString());
		assertThat(row(first)).containsEntry("status", "SENT");
		assertThat(row(second)).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("403(봇 차단): FAILED이고 주민의 텔레그램 연결은 자동으로 해제하지 않음")
	void blockedIsFailedButStillLinked() {
		long id = duePending(3L);
		willThrow(new TelegramApiException(Kind.PERMANENT, 403, null,
				"텔레그램 sendMessage 실패 (403): Forbidden: bot was blocked by the user"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		newDispatcher().runOnce();

		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("attempt_count", 1)
			.containsEntry("last_error", "봇 차단: 텔레그램 sendMessage 실패 (403): Forbidden: bot was blocked by the user");
		assertThat(this.jdbc.queryForObject("SELECT telegram_chat_id FROM users WHERE id = 3", Long.class))
			.isEqualTo(920100003L);
	}

	@Test
	@DisplayName("400(채팅 없음 등)은 FAILED이고 '봇 차단:'을 붙이지 않는다")
	void badRequestIsFailedWithoutBlockedPrefix() {
		long id = duePending(3L);
		willThrow(new TelegramApiException(Kind.PERMANENT, 400, null, "텔레그램 sendMessage 실패 (400): Bad Request: chat not found"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		newDispatcher().runOnce();

		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("last_error", "텔레그램 sendMessage 실패 (400): Bad Request: chat not found");
	}

	@Test
	@DisplayName("설정 문제(401): PENDING, 횟수는 보낸 만큼 +1(진단용), 쉬는 시각(1분) + 1초 뒤로")
	void configKeepsPending() {
		long id = duePending(3L);
		this.jdbc.update("UPDATE notification SET attempt_count = 2 WHERE id = ?", id);
		willThrow(new TelegramApiException(Kind.CONFIG, 401, null, "텔레그램 sendMessage 실패 (401): Unauthorized"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		newDispatcher().runOnce();

		assertThat(row(id)).containsEntry("status", "PENDING")
			.containsEntry("attempt_count", 3)
			.containsEntry("next_attempt_at", NOW_SECONDS.plusMinutes(1).plusSeconds(1));
	}

	@Test
	@DisplayName("429: PENDING, 횟수 +1, retry_after + 1초 뒤로")
	void tooManyRequests() {
		long id = duePending(3L);
		willThrow(new TelegramApiException(Kind.TRANSIENT, 429, Duration.ofSeconds(12), "텔레그램 sendMessage 실패 (429)"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		newDispatcher().runOnce();

		assertThat(row(id)).containsEntry("status", "PENDING")
			.containsEntry("attempt_count", 1)
			.containsEntry("next_attempt_at", NOW_SECONDS.plusSeconds(13));
	}

	@Test
	@DisplayName("이벤트는 3일 전 감지인데 알림 작업은 방금 만들어짐(워커 장애로 늦게 도착): 보내지 않고 FAILED (D-10 v2.14)")
	void lateArrivedOldEventIsNotSent() {
		long id = pending(event(Duration.ofDays(3)), 3L, NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusSeconds(5));

		newDispatcher().runOnce();

		then(this.client).should(never()).sendMessage(anyLong(), anyString());
		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("last_error", NotificationSendService.STALE_ERROR)
			.containsEntry("attempt_count", 0);
	}

	@Test
	@DisplayName("감지 시각부터 정확히 24시간이면 보낸다 (경과는 24시간 전)")
	void exactly24HoursIsSent() {
		long id = pending(event(Duration.ofHours(24)), 3L, NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusMinutes(1));

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(920100003L), contains("(24시간 전)"));
		assertThat(row(id)).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("감지 시각부터 24시간 1초면 보내지 않고 FAILED, 고정 문구, 횟수 그대로")
	void over24HoursIsFailed() {
		long id = pending(event(Duration.ofHours(24).plusSeconds(1)), 3L, NOW_SECONDS.minusSeconds(1),
				NOW_SECONDS.minusMinutes(1));

		newDispatcher().runOnce();

		then(this.client).should(never()).sendMessage(anyLong(), anyString());
		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("last_error", NotificationSendService.STALE_ERROR)
			.containsEntry("attempt_count", 0);
	}

	@Test
	@DisplayName("알림 작업이 오래전에 만들어졌어도 감지 시각부터 24시간이 안 됐으면 보낸다 (기준은 created_at이 아님)")
	void oldCreatedAtButRecentEventIsSent() {
		long id = pending(event(Duration.ofHours(23)), 3L, NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusHours(30));

		newDispatcher().runOnce();

		assertThat(row(id)).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("운영자 알림: 행의 chat_id(설정값)로 보내고 문구·운영자 웹 링크가 맞으면 SENT, 횟수 1")
	void operatorAlertIsSent() {
		String eventId = event(Duration.ofMinutes(10));
		long id = operatorPending(eventId, NOW_SECONDS.minusSeconds(1));

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(OPERATOR_CHAT, """
				주민 실제 의심 응답
				201호 현관 · 23시 35분 감지
				주민이 '실제 의심 상황이에요'로 응답했어요
				운영자 웹: http://localhost:5173/admin/?event=%s""".formatted(eventId));
		assertThat(row(id)).containsEntry("status", "SENT")
			.containsEntry("sent_at", NOW_SECONDS)
			.containsEntry("attempt_count", 1)
			.containsEntry("chat_id", OPERATOR_CHAT);
	}

	@Test
	@DisplayName("주민 알림과 운영자 알림이 한 묶음에 섞여도 각자의 수신처로 모두 보낸다")
	void residentAndOperatorInOneBatch() {
		String eventId = event(Duration.ofSeconds(30));
		long resident = pending(eventId, 3L, NOW_SECONDS.minusSeconds(2));
		long operator = operatorPending(eventId, NOW_SECONDS.minusSeconds(1));

		newDispatcher().runOnce();

		InOrder order = inOrder(this.client);
		order.verify(this.client).sendMessage(eq(920100003L), contains("침입 의심 감지"));
		order.verify(this.client).sendMessage(eq(OPERATOR_CHAT), contains("주민 실제 의심 응답"));
		assertThat(row(resident)).containsEntry("status", "SENT");
		assertThat(row(operator)).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("감지 30시간 뒤에 들어온 주민 알림은 방금 만들어졌어도 보내지 않고 FAILED (주민 알림은 감지 시각 기준)")
	void residentAlertCreated30HoursAfterDetectionIsFailed() {
		long id = pending(event(Duration.ofHours(30)), 3L, NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusMinutes(1));

		newDispatcher().runOnce();

		then(this.client).should(never()).sendMessage(anyLong(), anyString());
		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("last_error", NotificationSendService.STALE_ERROR)
			.containsEntry("attempt_count", 0);
	}

	@Test
	@DisplayName("감지 30시간 뒤의 실제 의심 응답으로 만든 운영자 알림은 보내고, 감지 시각에 날짜가 붙는다")
	void operatorAlertCreated30HoursAfterDetectionIsSent() {
		long id = operatorPending(event(Duration.ofHours(30)), NOW_SECONDS.minusSeconds(1));

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(OPERATOR_CHAT), contains("201호 현관 · 11월 4일 17시 45분 감지"));
		assertThat(row(id)).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("운영자 알림은 만든 시각부터 정확히 24시간이면 보낸다")
	void operatorAlertExactly24HoursAfterCreationIsSent() {
		long id = operatorPending(event(Duration.ofHours(30)), NOW_SECONDS.minusSeconds(1), NOW_SECONDS.minusHours(24));

		newDispatcher().runOnce();

		then(this.client).should().sendMessage(eq(OPERATOR_CHAT), contains("주민 실제 의심 응답"));
		assertThat(row(id)).containsEntry("status", "SENT");
	}

	@Test
	@DisplayName("운영자 알림은 만든 시각부터 24시간 1초면 보내지 않고 FAILED, 운영자용 문구, 횟수 그대로")
	void staleOperatorAlertIsFailed() {
		long id = operatorPending(event(Duration.ofHours(30)), NOW_SECONDS.minusSeconds(1),
				NOW_SECONDS.minusHours(24).minusSeconds(1));

		newDispatcher().runOnce();

		then(this.client).should(never()).sendMessage(anyLong(), anyString());
		assertThat(row(id)).containsEntry("status", "FAILED")
			.containsEntry("last_error", NotificationSendService.OPERATOR_STALE_ERROR)
			.containsEntry("attempt_count", 0);
	}

	@Test
	@DisplayName("운영자 알림의 일시적 실패도 PENDING으로 남고 쉬는 시각(30초) + 1초 뒤로 미룬다")
	void operatorAlertOutageIsRetried() {
		long id = operatorPending(event(Duration.ofSeconds(30)), NOW_SECONDS.minusSeconds(1));
		willThrow(new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502): HTTP 502"))
			.given(this.client)
			.sendMessage(anyLong(), anyString());

		newDispatcher().runOnce();

		assertThat(row(id)).containsEntry("status", "PENDING")
			.containsEntry("attempt_count", 1)
			.containsEntry("next_attempt_at", NOW_SECONDS.plusSeconds(31));
	}

	@Test
	@DisplayName("카메라 중단 알림 행은 가져가지 않는다 (아직 발송 대상 아님)")
	void cameraDownIsNotClaimed() {
		this.jdbc.update("""
				INSERT INTO notification (type, camera_id, chat_id, next_attempt_at, dedup_key)
				VALUES ('OPERATOR_CAMERA_DOWN', 'cam-01', ?, ?, ?)""", OPERATOR_CHAT, NOW_SECONDS.minusSeconds(1),
				CAMERA_DOWN_KEY);

		assertThat(this.service.claim(20).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("서버가 발송 중에 죽음: 가져오기만 하고 결과가 없으면 2분 동안은 안 잡히고, 2분 뒤 다시 잡힌다")
	void crashedReservationIsRetaken() {
		long id = duePending(3L);
		this.service.claim(20);

		this.clock.advance(Duration.ofSeconds(119));
		assertThat(this.service.claim(20).ids()).isEmpty();

		this.clock.advance(Duration.ofSeconds(1));
		assertThat(this.service.claim(20).ids()).containsExactly(id);
	}

	@Test
	@DisplayName("예약이 풀려 다른 작업자가 다시 잡은 행: 앞 작업자의 결과 기록은 0행이고 뒤 작업자의 결과를 덮어쓰지 않음")
	void staleReservationDoesNotOverwrite() {
		long id = duePending(3L);
		LocalDateTime tokenA = this.service.claim(20).reservedUntil();
		this.clock.advance(Duration.ofMinutes(3));
		LocalDateTime tokenB = this.service.claim(20).reservedUntil();

		// 앞 작업자가 늦게 결과를 남기려 함
		assertThat(this.service.recordSent(id, tokenA, this.clock.nowKst())).isZero();
		assertThat(this.service.recordFailed(id, tokenA, "늦은 실패")).isZero();
		assertThat(this.service.recordRetry(id, tokenA, this.clock.nowKst().plusMinutes(1), "늦은 장애")).isZero();
		assertThat(row(id)).containsEntry("status", "PENDING").containsEntry("next_attempt_at", tokenB);

		// 뒤 작업자의 결과는 기록됨
		assertThat(this.service.recordSent(id, tokenB, this.clock.nowKst())).isEqualTo(1);
		assertThat(row(id)).containsEntry("status", "SENT").containsEntry("attempt_count", 1);
		assertThat(this.service.recordFailed(id, tokenA, "늦은 실패")).isZero();
		assertThat(row(id)).containsEntry("status", "SENT").containsEntry("last_error", null);
	}

	@Test
	@DisplayName("두 작업자가 동시에 돌아도 행마다 한 번만 보낸다 (FOR UPDATE SKIP LOCKED)")
	void twoDispatchersSendOnce() throws Exception {
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			String eventId = event(Duration.ofSeconds(30));
			for (long userId : CHATS.keySet()) {
				ids.add(pending(eventId, userId, NOW_SECONDS.minusSeconds(1)));
			}
		}
		NotificationDispatcher a = newDispatcher();
		NotificationDispatcher b = newDispatcher();

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch go = new CountDownLatch(1);
			List<Future<?>> runs = new ArrayList<>();
			for (NotificationDispatcher dispatcher : List.of(a, b)) {
				runs.add(pool.submit(() -> {
					go.await();
					// 묶음은 20개라 32개를 다 보내려면 두세 번 돈다
					for (int i = 0; i < 3; i++) {
						dispatcher.runOnce();
					}
					return null;
				}));
			}
			go.countDown();
			for (Future<?> run : runs) {
				run.get(60, TimeUnit.SECONDS);
			}
		}
		finally {
			pool.shutdownNow();
		}

		ArgumentCaptor<Long> chats = ArgumentCaptor.forClass(Long.class);
		ArgumentCaptor<String> texts = ArgumentCaptor.forClass(String.class);
		then(this.client).should(times(ids.size())).sendMessage(chats.capture(), texts.capture());
		List<String> sentPairs = new ArrayList<>();
		for (int i = 0; i < chats.getAllValues().size(); i++) {
			String text = texts.getAllValues().get(i);
			sentPairs.add(chats.getAllValues().get(i) + "|" + text.substring(text.indexOf("/events/")));
		}
		assertThat(sentPairs).doesNotHaveDuplicates().hasSize(ids.size());
		assertThat(this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM notification WHERE event_id LIKE ? AND status = 'SENT' AND attempt_count = 1",
				Integer.class, PREFIX + "%"))
			.isEqualTo(ids.size());
	}

}
