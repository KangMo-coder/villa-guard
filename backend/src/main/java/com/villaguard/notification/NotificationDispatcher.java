package com.villaguard.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.villaguard.config.TelegramProperties;
import com.villaguard.notification.RetryPolicy.Decision;
import com.villaguard.telegram.ConditionalOnTelegramEnabled;
import com.villaguard.telegram.DurationText;
import com.villaguard.telegram.TelegramApiException;
import com.villaguard.telegram.TelegramClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 알림 발송 작업자 (Transactional Outbox, contracts 5장, tables.md 3.13). 1초마다 한 번 돈다.
 * 주민 침입 알림과 운영자 실제 의심 응답 알림(BE-16)을 같은 규칙으로 보낸다.
 * <ul>
 * <li>보낼 시각이 된 PENDING 알림을 최대 20개 가져와 2분 예약하고(NotificationSendService), 트랜잭션 밖에서 하나씩 보낸다.
 * 오래된 PENDING도 보낸다(D-10 v2.13). 24시간이 넘은 것만(주민 알림은 감지 시각, 운영자 알림은 만든 시각부터) 발송 직전 확인에서 정리한다(D-10)</li>
 * <li>간격: 보낼 때마다 50ms 이상, 같은 채팅은 1초 이상 (텔레그램 발송 속도 제한)</li>
 * <li>예약 만료 30초 전이 지나면 남은 행은 보내지 않고 둔다. 예약이 풀리면 다시 잡힌다</li>
 * <li>문구는 보내기 직전 시각으로 만든다. 재시도 때도 다시 계산한다</li>
 * <li>실패 처리는 RetryPolicy. 일시적 실패(장애)·429·설정 문제(401·404)는 작업자 전체가 쉬고, 묶음의 남은 행은 쉬는 시각으로,
 * 실패한 행은 쉬는 시각 + 1초로 미룬다(맨 뒤로: 그 행만의 문제여도 다른 알림을 막지 않게)</li>
 * <li>장애가 이어지면 쉬는 시간이 30초·1분·2분·5분으로 늘고, 한 건이라도 성공하면 처음으로 돌아간다</li>
 * <li>예상 못 한 예외가 나면 그 행은 기록하지 않고 넘어간다. 예약이 풀리면 다시 잡힌다</li>
 * </ul>
 * 로그에는 알림 id·종류·시도 횟수·실패 종류만 남기고 토큰·chat_id는 남기지 않는다.
 * 발송 성공은 건마다 INFO, 다시 미룰 때는 건마다 WARN(쉬는 시간·다음 시도·연속 장애 횟수)으로 남긴다. 같은 쉬는 이유의 시작 로그는 처음 한 번만,
 * 풀리면 장애 시간(처음 실패부터)과 실패 횟수를 붙여 정상으로 돌아왔다고 한 번 남긴다.
 * <p>
 * 텔레그램이 꺼져 있으면 만들지 않는다. 테스트는 app.telegram.dispatcher-enabled=false로 끈다(application-test.yml).
 */
@Component
@ConditionalOnTelegramEnabled
@ConditionalOnProperty(name = "app.telegram.dispatcher-enabled", havingValue = "true", matchIfMissing = true)
public class NotificationDispatcher {

	private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

	static final int BATCH_SIZE = 20;

	static final Duration SEND_GAP = Duration.ofMillis(50);

	static final Duration SAME_CHAT_GAP = Duration.ofSeconds(1);

	/** 예약 만료까지 이보다 적게 남으면 보내지 않는다 */
	static final Duration RESERVATION_MARGIN = Duration.ofSeconds(30);

	static final String RECOVERED_LOG = "텔레그램 발송이 다시 정상입니다";

	/** 실패한 행을 묶음의 남은 행보다 뒤로 보내는 간격 */
	static final Duration FAILED_ROW_DELAY = Duration.ofSeconds(1);

	/** 403(주민이 봇을 차단)일 때 last_error 앞에 붙인다. 운영자가 알림이 안 가는 세대를 찾을 수 있게 */
	static final String BLOCKED_PREFIX = "봇 차단: ";

	private static final int FORBIDDEN = 403;

	/** 기다리기 (테스트에서는 시계만 앞으로 보냄) */
	@FunctionalInterface
	interface Sleeper {

		void sleep(Duration duration) throws InterruptedException;

	}

	private final NotificationSendService service;

	private final TelegramClient client;

	private final NotificationMessageFormatter formatter;

	private final Clock clock;

	private final Sleeper sleeper;

	/** 이 시각 전까지는 가져오지 않는다 (장애·429·설정 문제). 쉬지 않으면 null */
	private LocalDateTime pausedUntil;

	/** 연속 장애 횟수 (일시적 실패마다 +1, 성공하면 0). 쉬는 시간을 정한다 */
	private int consecutiveOutages;

	/** 지금 이어지고 있는 쉬는 이유 (같은 로그를 반복하지 않으려고) */
	private String currentProblem;

	/** 이번 장애(쉬게 만든 실패가 이어지는 동안)의 첫 실패 시각. 정상이면 null */
	private LocalDateTime troubleStartedAt;

	/** 이번 장애의 실패 횟수 (쉬게 만든 실패만). 정상이면 0 */
	private int troubleFailures;

	private LocalDateTime lastSentAt;

	/** 채팅별 마지막 발송 시각 (1초 간격). 1초가 지난 것은 지운다 */
	private final Map<Long, LocalDateTime> lastSentByChat = new HashMap<>();

	@Autowired
	public NotificationDispatcher(NotificationSendService service, TelegramClient client,
			TelegramProperties properties, Clock clock) {
		this(service, client, new NotificationMessageFormatter(properties.frontUrl()), clock, Thread::sleep);
	}

	NotificationDispatcher(NotificationSendService service, TelegramClient client,
			NotificationMessageFormatter formatter, Clock clock, Sleeper sleeper) {
		this.service = service;
		this.client = client;
		this.formatter = formatter;
		this.clock = clock;
		this.sleeper = sleeper;
	}

	@Scheduled(fixedDelayString = "PT1S")
	public void tick() {
		try {
			runOnce();
		}
		catch (RuntimeException e) {
			// 예외 메시지·원인에 토큰이나 chat_id가 섞일 수 있어서 예외 종류만 남긴다
			log.error("알림 발송 작업 오류 ({})", e.getClass().getName());
		}
	}

	/** 묶음 하나를 가져와 보낸다 */
	synchronized void runOnce() {
		LocalDateTime now = now();
		if (this.pausedUntil != null && now.isBefore(this.pausedUntil)) {
			return;
		}
		this.pausedUntil = null;
		this.lastSentByChat.values().removeIf((sentAt) -> !sentAt.plus(SAME_CHAT_GAP).isAfter(now));
		ClaimedBatch batch = this.service.claim(BATCH_SIZE);
		if (batch.isEmpty()) {
			return;
		}
		List<Long> ids = batch.ids();
		LocalDateTime reservedUntil = batch.reservedUntil();
		for (int i = 0; i < ids.size(); i++) {
			long id = ids.get(i);
			if (!now().isBefore(reservedUntil.minus(RESERVATION_MARGIN))) {
				log.info("예약 만료가 가까워 남은 알림 {}건은 예약이 풀린 뒤 보냄", ids.size() - i);
				return;
			}
			try {
				Optional<DispatchItem> prepared = this.service.prepare(id, reservedUntil);
				if (prepared.isEmpty()) {
					continue;
				}
				if (!waitForTurn(prepared.get().chatId())) {
					return;
				}
				if (!send(prepared.get())) {
					// 작업자가 쉬게 됨: 남은 행도 쉬는 시간 뒤로
					this.service.deferAll(ids.subList(i + 1, ids.size()), reservedUntil, this.pausedUntil);
					return;
				}
			}
			catch (RuntimeException e) {
				// 그 행은 기록하지 않는다. 예약이 풀리면 다시 잡힌다
				log.error("알림 발송 중 오류, 예약이 풀리면 다시 시도 id={} ({})", id, e.getClass().getName());
			}
		}
	}

	/** @return 계속 보내도 되면 true, 작업자가 쉬게 되면 false */
	private boolean send(DispatchItem item) {
		LocalDateTime sendAt = now();
		String text = this.formatter.format(item, sendAt);
		this.lastSentAt = sendAt;
		this.lastSentByChat.put(item.chatId(), sendAt);
		try {
			this.client.sendMessage(item.chatId(), text);
		}
		catch (TelegramApiException e) {
			return failed(item, e);
		}
		this.service.recordSent(item.id(), item.reservedUntil(), now());
		log.info("알림 발송 완료 id={} type={} attempt={}", item.id(), item.type(), item.attemptCount() + 1);
		this.consecutiveOutages = 0;
		if (this.currentProblem != null && this.troubleStartedAt != null) {
			log.info("{} (장애 {}, 실패 {}번)", RECOVERED_LOG,
					DurationText.of(Duration.between(this.troubleStartedAt, now())), this.troubleFailures);
		}
		// 재시도 기록이 예외로 끝나 장애 시각만 남은 경우도 있어서 성공하면 항상 지운다
		this.currentProblem = null;
		this.troubleStartedAt = null;
		this.troubleFailures = 0;
		return true;
	}

	private boolean failed(DispatchItem item, TelegramApiException e) {
		if (RetryPolicy.isOutage(e)) {
			this.consecutiveOutages++;
		}
		Decision decision = RetryPolicy.decide(e, this.consecutiveOutages);
		LocalDateTime failedAt = now();
		if (!decision.pausesDispatcher()) {
			boolean blocked = e.httpStatus() != null && e.httpStatus() == FORBIDDEN;
			this.service.recordFailed(item.id(), item.reservedUntil(),
					blocked ? BLOCKED_PREFIX + e.getMessage() : e.getMessage());
			log.info("알림 발송 실패 id={} {} ({}) → FAILED: {}", item.id(), e.kind(), e.httpStatus(), e.getMessage());
			return true;
		}
		if (this.troubleStartedAt == null) {
			this.troubleStartedAt = failedAt;
		}
		this.troubleFailures++;
		this.pausedUntil = failedAt.plus(decision.delay());
		LocalDateTime nextAttemptAt = this.pausedUntil.plus(FAILED_ROW_DELAY);
		this.service.recordRetry(item.id(), item.reservedUntil(), nextAttemptAt, e.getMessage());
		String problem = e.kind() + ":" + e.httpStatus();
		if (!problem.equals(this.currentProblem)) {
			this.currentProblem = problem;
			log.warn("텔레그램 발송 쉼 ({}초부터, {}): {}", decision.delay().toSeconds(), reason(e), e.getMessage());
		}
		log.warn("알림 발송 다시 미룸 id={} attempt={} {}({}), {}초 쉼, 다음 시도 {}{}", item.id(), item.attemptCount() + 1,
				e.kind(), (e.httpStatus() != null) ? e.httpStatus() : "네트워크", decision.delay().toSeconds(),
				nextAttemptAt.truncatedTo(ChronoUnit.SECONDS),
				RetryPolicy.isOutage(e) ? " (연속 장애 " + this.consecutiveOutages + "번째)" : "");
		return false;
	}

	private static String reason(TelegramApiException e) {
		if (e.kind() == TelegramApiException.Kind.CONFIG) {
			return "봇 토큰을 확인해 주세요";
		}
		return RetryPolicy.isOutage(e) ? "텔레그램 연결 장애, 풀릴 때까지 늘려 가며 쉼" : "텔레그램 속도 제한";
	}

	/** 발송 간격을 지킨다. 기다리는 중에 멈추면(interrupt) false */
	private boolean waitForTurn(long chatId) {
		LocalDateTime now = now();
		LocalDateTime readyAt = now;
		if (this.lastSentAt != null) {
			readyAt = later(readyAt, this.lastSentAt.plus(SEND_GAP));
		}
		LocalDateTime lastToChat = this.lastSentByChat.get(chatId);
		if (lastToChat != null) {
			readyAt = later(readyAt, lastToChat.plus(SAME_CHAT_GAP));
		}
		Duration wait = Duration.between(now, readyAt);
		if (wait.isZero() || wait.isNegative()) {
			return true;
		}
		try {
			this.sleeper.sleep(wait);
			return true;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private static LocalDateTime later(LocalDateTime a, LocalDateTime b) {
		return a.isAfter(b) ? a : b;
	}

	private LocalDateTime now() {
		return LocalDateTime.now(this.clock);
	}

}
