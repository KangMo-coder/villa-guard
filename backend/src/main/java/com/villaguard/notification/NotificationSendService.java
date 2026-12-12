package com.villaguard.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import com.villaguard.event.Event;
import com.villaguard.event.EventLevel;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 발송 작업자의 DB 작업 (tables.md 3.13). 모두 짧은 트랜잭션이고 텔레그램 호출은 트랜잭션 밖(NotificationDispatcher)에서 한다.
 * <ol>
 * <li>가져오기: 보낼 시각이 된 PENDING 알림(주민 침입·운영자 실제 의심 응답)을 FOR UPDATE SKIP LOCKED로 잠그고 next_attempt_at을 지금 + 2분으로 미뤄(예약) 커밋한다.
 * 서버가 보내는 중에 죽으면 행은 PENDING 그대로라 2분 뒤에 다시 잡힌다</li>
 * <li>발송 직전 확인: 주민 알림은 이벤트 감지 시각(started_at), 운영자 알림은 알림 작업을 만든 시각(created_at)부터 24시간이 넘었으면 보내지 않고 FAILED.
 * 주민 알림은 users.telegram_chat_id를 다시 읽어 NULL(해제)이면 FAILED, 바뀌었으면 행의 chat_id를 현재 값으로.
 * 운영자 알림은 행의 chat_id(만들 때의 설정값)로 보낸다. 예약 조건 안에서 판단하므로 다른 작업자가 보내는 중인 행을 바꾸지 않는다</li>
 * <li>결과 기록: PENDING이고 예약 시각이 그대로인 행만 바꾼다. 예약이 풀려 다른 작업자가 다시 잡았으면 0행.
 * attempt_count는 sendMessage를 부른 횟수(진단용)라 결과와 관계없이 1 올린다</li>
 * </ol>
 * 시각은 모두 초 단위로 잘라 쓴다. next_attempt_at은 DATETIME(초)이라 소수점이 있는 값을 넣으면 MySQL이 반올림해서,
 * 예약 시각 비교(next_attempt_at = 예약 시각)가 같은 시각인데도 맞지 않게 된다.
 */
@Service
public class NotificationSendService {

	/** 예약 시간. 이 안에 보내고 결과를 남긴다 */
	static final Duration RESERVATION = Duration.ofMinutes(2);

	/** 발송 직전 확인에서 연결 해제를 발견했을 때 last_error */
	static final String UNLINKED_ERROR = "텔레그램 연결 해제됨";

	/**
	 * 기준 시각부터 이 시간이 넘도록 못 보냈으면 보내지 않고 FAILED. 정확히 24시간이면 보낸다 (D-10).
	 * 장애가 길어져도 늦게라도 보내되 끝없이 쌓이지 않게 하는 상한.
	 * 주민 알림은 감지 시각(started_at) 기준이라, 워커 장애로 이벤트가 늦게 도착해 알림 작업이 뒤늦게 만들어져도 오래전 일을 알리지 않는다.
	 * 운영자 알림은 알림 작업을 만든 시각(created_at) 기준이라, 감지 하루 뒤에 들어온 실제 의심 응답도 알린다
	 */
	static final Duration STALE_AFTER = Duration.ofHours(24);

	/** 주민 알림: 감지 후 24시간이 지나 보내지 않았을 때 last_error */
	static final String STALE_ERROR = "감지 후 24시간 안에 보내지 못함";

	/** 운영자 알림: 만든 뒤 24시간이 지나 보내지 않았을 때 last_error */
	static final String OPERATOR_STALE_ERROR = "응답 알림을 만든 뒤 24시간 안에 보내지 못함";

	/** notification.last_error VARCHAR(500) */
	private static final int LAST_ERROR_MAX = 500;

	private final NotificationRepository repository;

	private final Clock clock;

	public NotificationSendService(NotificationRepository repository, Clock clock) {
		this.repository = repository;
		this.clock = clock;
	}

	/** 보낼 시각이 된 알림(주민 침입·운영자 실제 의심 응답)을 최대 limit개 가져와 예약한다 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public ClaimedBatch claim(int limit) {
		LocalDateTime now = seconds(LocalDateTime.now(this.clock));
		List<Long> ids = this.repository.lockDueIds(now, limit);
		if (ids.isEmpty()) {
			return new ClaimedBatch(List.of(), null);
		}
		LocalDateTime reservedUntil = now.plus(RESERVATION);
		this.repository.reserve(ids, reservedUntil);
		return new ClaimedBatch(List.copyOf(ids), reservedUntil);
	}

	/**
	 * 발송 직전 확인. 보낼 수 있으면 보낼 값을 돌려준다. 예약이 풀렸거나 이미 처리됐으면, 또는 24시간 지남(기준은 STALE_AFTER)·연결 해제(FAILED로 기록,
	 * 보내지 않았으므로 attempt_count는 그대로)면 비어 있다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Optional<DispatchItem> prepare(long id, LocalDateTime reservedUntil) {
		Notification notification = this.repository.findReserved(id, reservedUntil).orElse(null);
		if (notification == null) {
			return Optional.empty();
		}
		Event event = notification.getEvent();
		LocalDateTime now = seconds(LocalDateTime.now(this.clock));
		// 운영자 알림은 응답이 감지 하루 뒤에도 올 수 있어 알림 작업을 만든 시각부터, 주민 알림은 감지 시각부터 센다
		boolean operatorAlert = notification.getType() == NotificationType.OPERATOR_SUSPICIOUS;
		LocalDateTime staleFrom = operatorAlert ? notification.getCreatedAt() : event.getStartedAt();
		if (staleFrom.plus(STALE_AFTER).isBefore(now)) {
			this.repository.markFailed(id, reservedUntil, 0, operatorAlert ? OPERATOR_STALE_ERROR : STALE_ERROR);
			return Optional.empty();
		}
		Long chatId = switch (notification.getType()) {
			case RESIDENT_INTRUSION -> currentResidentChatId(notification, reservedUntil);
			// 운영자 알림은 만들 때 복사한 설정값(TELEGRAM_OPERATOR_CHAT_ID)으로 보낸다. 설정은 재시작해야 바뀌어서 다시 읽지 않는다
			case OPERATOR_SUSPICIOUS -> notification.getChatId();
			default -> throw new IllegalStateException("발송 작업자가 보내지 않는 알림 유형: " + notification.getType());
		};
		if (chatId == null) {
			return Optional.empty();
		}
		return Optional.of(new DispatchItem(id, notification.getType(), reservedUntil, chatId,
				notification.getAttemptCount(), event.getId(), levelOf(notification), event.getAction(),
				event.getZone().getName(), event.getStartedAt()));
	}

	/**
	 * 주민 알림의 수신처: users.telegram_chat_id를 다시 읽는다. 해제(NULL)면 FAILED로 기록하고 null,
	 * 바뀌었으면 행의 chat_id를 현재 값으로 바꾼다(tables.md 3.13 발송 직전 수신처 확인).
	 */
	private Long currentResidentChatId(Notification notification, LocalDateTime reservedUntil) {
		Long currentChatId = notification.getRecipient().getTelegramChatId();
		if (currentChatId == null) {
			this.repository.markFailed(notification.getId(), reservedUntil, 0, UNLINKED_ERROR);
			return null;
		}
		if (!currentChatId.equals(notification.getChatId())) {
			this.repository.redirect(notification.getId(), reservedUntil, currentChatId);
		}
		return currentChatId;
	}

	/**
	 * 알림 제목의 등급: 알림 작업을 만든 때의 등급(notification.level). 상향 뒤에 늦게 나가는 CAUTION 알림도 CAUTION 제목이다.
	 * level이 NULL인 행(V2를 모르는 이전 버전 앱으로 되돌린 동안 만든 행, V3 전까지만 있을 수 있음)은 이벤트 등급을 쓴다.
	 * 운영자 알림은 level이 NULL이라 이벤트 등급이 들어가지만 문구에는 쓰지 않는다.
	 * 5분 재발송 제한(NotificationRepository.existsNotifiedEventBetween)도 같은 규칙이다.
	 * 행동은 이벤트의 지금 값을 보여 준다
	 */
	private static EventLevel levelOf(Notification notification) {
		return (notification.getLevel() != null) ? notification.getLevel() : notification.getEvent().getLevel();
	}

	/** 텔레그램 접수 성공. 바뀐 행 수(0이면 예약이 풀려 다른 작업자가 잡은 행) */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public int recordSent(long id, LocalDateTime reservedUntil, LocalDateTime sentAt) {
		return this.repository.markSent(id, reservedUntil, seconds(sentAt));
	}

	/**
	 * 최종 실패(400·403 등): FAILED. attempt_count +1. 바뀐 행 수를 돌려준다.
	 *
	 * @param error 실패 사유. TelegramApiException 메시지(토큰을 가렸고 chat_id 없음)만 넘긴다
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public int recordFailed(long id, LocalDateTime reservedUntil, String error) {
		return this.repository.markFailed(id, reservedUntil, 1, truncate(error));
	}

	/**
	 * 장애·429·설정 문제: PENDING 그대로 nextAttemptAt에 다시. attempt_count +1. 바뀐 행 수를 돌려준다.
	 *
	 * @param error 실패 사유. TelegramApiException 메시지(토큰을 가렸고 chat_id 없음)만 넘긴다
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public int recordRetry(long id, LocalDateTime reservedUntil, LocalDateTime nextAttemptAt, String error) {
		return this.repository.retryAt(id, reservedUntil, seconds(nextAttemptAt), 1, truncate(error));
	}

	/** 작업자가 쉬게 되어 보내지 못한 행을 nextAttemptAt으로 미룬다 (횟수는 그대로) */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public int deferAll(List<Long> ids, LocalDateTime reservedUntil, LocalDateTime nextAttemptAt) {
		if (ids.isEmpty()) {
			return 0;
		}
		return this.repository.deferAll(ids, reservedUntil, seconds(nextAttemptAt));
	}

	private static LocalDateTime seconds(LocalDateTime value) {
		return value.truncatedTo(ChronoUnit.SECONDS);
	}

	private static String truncate(String error) {
		if (error == null || error.length() <= LAST_ERROR_MAX) {
			return error;
		}
		return error.substring(0, LAST_ERROR_MAX);
	}

}
