package com.villaguard.telegram;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.villaguard.telegram.TelegramApiException.Kind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 텔레그램 long polling (D-01, D-14: 학과 AWS가 HTTPS 전이라 webhook이 아님). 전용 스레드 하나에서 getUpdates를 반복한다.
 * <ul>
 * <li>offset은 메모리에만 둔다. 다음 호출에 마지막 update_id + 1을 넘기면 텔레그램이 그 앞을 지운다. 재시작하면 마지막 묶음이
 * 한 번 더 올 수 있지만 /start 처리가 같은 결과(ALREADY_LINKED)라 괜찮다</li>
 * <li>한 메시지 처리에서 예외가 나면 로그만 남기고 다음으로 넘어간다(같은 메시지에서 멈추지 않게). 주민은 Start를 다시 누르면 된다</li>
 * <li>401·404(토큰이 틀림): 1분 쉼. 409(같은 토큰으로 다른 곳에서 polling 중이거나 webhook 설정됨): 경고 후 30초 쉼.
 * 네트워크·5xx: 5초, 429: retry_after만큼</li>
 * <li>같은 문제는 처음 한 번 로그를 남기고, 이어지면 5분마다 실패 횟수와 지난 시간을 WARN으로 요약한다. 풀리면 장애 시간(처음 실패부터)과
 * 실패 횟수를 붙여 정상으로 돌아왔다고 한 번 남긴다. 로그에 토큰·chat_id는 없다</li>
 * </ul>
 * 텔레그램이 꺼져 있으면 만들지 않는다. 테스트는 app.telegram.polling-enabled=false로 끈다(application-test.yml).
 */
@Component
@ConditionalOnTelegramEnabled
@ConditionalOnProperty(name = "app.telegram.polling-enabled", havingValue = "true", matchIfMissing = true)
public class TelegramPoller implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(TelegramPoller.class);

	/** 텔레그램 쪽 대기 시간(초). polling 읽기 시간 제한(TelegramConfig.POLL_READ_TIMEOUT 35초)보다 짧게 */
	static final int POLL_TIMEOUT_SECONDS = 25;

	static final Duration CONFIG_PAUSE = Duration.ofMinutes(1);

	static final Duration CONFLICT_PAUSE = Duration.ofSeconds(30);

	static final Duration TRANSIENT_PAUSE = Duration.ofSeconds(5);

	/** 같은 실패가 이어질 때 요약 로그를 남기는 간격 */
	static final Duration SUMMARY_INTERVAL = Duration.ofMinutes(5);

	static final String RECOVERED_LOG = "텔레그램 polling이 다시 정상입니다";

	private final TelegramClient client;

	private final TelegramUpdateHandler handler;

	private final Clock clock;

	/** 다음 getUpdates의 offset. 처음에는 null */
	private Long offset;

	/** 지금 이어지고 있는 문제 (같은 로그를 반복하지 않으려고). 정상이면 null */
	private String currentProblem;

	/** 이번 장애의 첫 실패 시각. 정상이면 null */
	private Instant problemStartedAt;

	/** 이번 장애의 실패 횟수. 정상이면 0 */
	private int failureCount;

	/** 실패 로그(처음 또는 요약)를 마지막으로 남긴 시각 */
	private Instant lastProblemLogAt;

	private volatile boolean running;

	private volatile Thread thread;

	public TelegramPoller(TelegramClient client, TelegramUpdateHandler handler, Clock clock) {
		this.client = client;
		this.handler = handler;
		this.clock = clock;
	}

	/**
	 * getUpdates 한 번과 받은 메시지 처리. 다음 호출 전까지 쉴 시간을 돌려준다(정상이면 0).
	 */
	Duration pollOnce() {
		List<TelegramUpdate> updates;
		try {
			updates = this.client.getUpdates(this.offset, POLL_TIMEOUT_SECONDS);
		}
		catch (TelegramApiException e) {
			return pauseFor(e);
		}
		if (this.currentProblem != null) {
			log.info("{} (장애 {}, 실패 {}번)", RECOVERED_LOG,
					DurationText.of(Duration.between(this.problemStartedAt, this.clock.instant())), this.failureCount);
			this.currentProblem = null;
			this.problemStartedAt = null;
			this.failureCount = 0;
			this.lastProblemLogAt = null;
		}
		for (TelegramUpdate update : updates) {
			try {
				this.handler.handle(update);
			}
			catch (RuntimeException e) {
				// DB 예외 메시지에는 chat_id 같은 값이 들어 있을 수 있어서 예외 종류만 남긴다
				log.error("텔레그램 메시지 처리 실패, 건너뜀 update_id={} ({})", update.updateId(), e.getClass().getName());
			}
			this.offset = update.updateId() + 1;
		}
		return Duration.ZERO;
	}

	private Duration pauseFor(TelegramApiException e) {
		Duration pause = switch (e.kind()) {
			case CONFIG -> CONFIG_PAUSE;
			case CONFLICT -> CONFLICT_PAUSE;
			case TRANSIENT -> (e.retryAfter() != null) ? e.retryAfter() : TRANSIENT_PAUSE;
			// getUpdates 요청 자체가 잘못됨. 바로 다시 불러도 같아서 설정 문제처럼 쉰다
			case PERMANENT -> CONFIG_PAUSE;
		};
		Instant now = this.clock.instant();
		if (this.problemStartedAt == null) {
			this.problemStartedAt = now;
		}
		this.failureCount++;
		String problem = e.kind() + ":" + e.httpStatus();
		if (Objects.equals(problem, this.currentProblem)) {
			if (!now.isBefore(this.lastProblemLogAt.plus(SUMMARY_INTERVAL))) {
				log.warn("텔레그램 polling 실패 계속 ({}번, {}째): {}", this.failureCount,
						DurationText.of(Duration.between(this.problemStartedAt, now)), e.getMessage());
				this.lastProblemLogAt = now;
			}
		}
		else {
			this.currentProblem = problem;
			this.lastProblemLogAt = now;
			String hint = switch (e.kind()) {
				case CONFIG -> "봇 토큰을 확인해 주세요";
				case CONFLICT -> "같은 토큰으로 다른 곳에서 polling 중이거나 webhook이 설정됨";
				default -> "잠시 뒤 다시 시도";
			};
			if (e.kind() == Kind.TRANSIENT) {
				log.info("텔레그램 polling 실패, {}초 뒤 다시 시도: {}", pause.toSeconds(), e.getMessage());
			}
			else {
				log.warn("텔레그램 polling 중단, {}초 쉼 ({}): {}", pause.toSeconds(), hint, e.getMessage());
			}
		}
		return pause;
	}

	private void loop() {
		while (this.running) {
			Duration pause;
			try {
				pause = pollOnce();
			}
			catch (RuntimeException e) {
				// 예외 메시지·원인에 토큰이나 chat_id가 섞일 수 있어서 예외 종류만 남긴다
				log.error("텔레그램 polling 오류 ({})", e.getClass().getName());
				pause = TRANSIENT_PAUSE;
			}
			if (!pause.isZero() && !sleep(pause)) {
				return;
			}
		}
	}

	/** 쉬는 중에 정지하면(interrupt) false */
	private static boolean sleep(Duration pause) {
		try {
			Thread.sleep(pause);
			return true;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	@Override
	public synchronized void start() {
		if (this.running) {
			return;
		}
		this.running = true;
		Thread polling = new Thread(this::loop, "telegram-polling");
		polling.setDaemon(true);
		this.thread = polling;
		polling.start();
		log.info("텔레그램 polling 시작");
	}

	@Override
	public synchronized void stop() {
		this.running = false;
		Thread polling = this.thread;
		if (polling == null) {
			return;
		}
		polling.interrupt();
		try {
			// getUpdates 대기 중이면 끊기는 데 조금 걸릴 수 있다
			polling.join(Duration.ofSeconds(5));
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		this.thread = null;
		log.info("텔레그램 polling 정지");
	}

	@Override
	public boolean isRunning() {
		return this.running;
	}

	/** 테스트용: polling 스레드가 아직 살아 있는지 */
	boolean threadAlive() {
		Thread polling = this.thread;
		return polling != null && polling.isAlive();
	}

}
