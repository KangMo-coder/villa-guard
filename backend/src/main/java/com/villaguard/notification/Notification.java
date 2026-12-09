package com.villaguard.notification;

import java.time.LocalDateTime;

import com.villaguard.camera.Camera;
import com.villaguard.event.Event;
import com.villaguard.event.EventLevel;
import com.villaguard.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 알림 작업 + 발송 기록 (docs/schema.sql notification, Transactional Outbox, contracts 5장, D-10).
 * 이벤트 저장과 같은 트랜잭션에서 PENDING 행을 넣고 발송 작업자가 읽어 보낸다.
 * 생성 규칙(BE-4)과 발송·재시도(BE-9)는 서호진 담당이라 이 클래스에는 매핑만 둔다.
 */
@Entity
@Table(name = "notification")
public class Notification {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private NotificationType type;

	/**
	 * 알림 작업을 만든 때의 등급 (V2, tables.md 3.13). 주민 침입 알림만 값이 있고 운영자 알림은 NULL.
	 * 이벤트 등급은 상향으로 바뀔 수 있어서 5분 재발송 제한 비교와 알림 제목은 이 값을 쓴다.
	 * V2 이전 행은 마이그레이션에서 이벤트 등급으로 채웠다
	 */
	@Enumerated(EnumType.STRING)
	@Column(length = 10)
	private EventLevel level;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "event_id", columnDefinition = "char(36)")
	private Event event;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "camera_id")
	private Camera camera;

	/** 주민 알림일 때만 */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "recipient_user_id")
	private User recipient;

	/** 실제로 보낸(보낼) 수신처. 주민은 users.telegram_chat_id, 운영자는 설정값 */
	@Column(name = "chat_id", nullable = false)
	private Long chatId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private NotificationStatus status = NotificationStatus.PENDING;

	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	/** 처음에는 DB 기본값(지금). 재시도 때 다음 시각으로 바꾼다 */
	@Generated
	@Column(name = "next_attempt_at", nullable = false)
	private LocalDateTime nextAttemptAt;

	/** 텔레그램 접수 성공 시각 (발송 지연 측정) */
	@Column(name = "sent_at")
	private LocalDateTime sentAt;

	@Column(name = "last_error", length = 500)
	private String lastError;

	/**
	 * 같은 작업이 두 번 생기지 않게 하는 키. 예: RESIDENT_INTRUSION:&lt;event_id&gt;:&lt;user_id&gt;:&lt;level&gt;.
	 * V2 이전에 만든 행은 끝에 등급이 없다 (tables.md 3.13)
	 */
	@Column(name = "dedup_key", length = 100, unique = true)
	private String dedupKey;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected Notification() {
	}

	public Notification(NotificationType type, Event event, Camera camera, User recipient, Long chatId,
			String dedupKey) {
		this.type = type;
		this.event = event;
		this.camera = camera;
		this.recipient = recipient;
		this.chatId = chatId;
		this.dedupKey = dedupKey;
	}

	/**
	 * 주민 침입 알림 작업 (tables.md 3.13 RESIDENT_INTRUSION). 상태는 PENDING, 다음 시도 시각은 DB 기본값(지금).
	 * chat_id는 지금 시점의 사용자 telegram_chat_id를 복사한다. 발송 직전 재확인은 BE-9 발송 작업자가 한다.
	 * 등급은 지금 이벤트 등급(알림 작업을 만든 때의 등급)이고 dedup_key 끝에도 붙인다.
	 * 상향하면 같은 이벤트·사용자에 CAUTION·SUSPECT 행이 하나씩 생길 수 있어서다
	 */
	public static Notification residentIntrusion(Event event, User recipient) {
		EventLevel level = event.getLevel();
		Notification notification = new Notification(NotificationType.RESIDENT_INTRUSION, event, null, recipient,
				recipient.getTelegramChatId(), NotificationType.RESIDENT_INTRUSION.name() + ":" + event.getId() + ":"
						+ recipient.getId() + ":" + level.name());
		notification.level = level;
		return notification;
	}

	/**
	 * 운영자 실제 의심 응답 알림 작업 (tables.md 3.13 OPERATOR_SUSPICIOUS, BE-16). 수신 사용자·등급은 없다(ck_notification_target).
	 * chat_id는 만드는 때의 운영자 수신처 설정값(TELEGRAM_OPERATOR_CHAT_ID)이고, 발송 작업자는 이 값으로 보낸다.
	 * 이벤트당 1회는 dedup_key({@link #operatorSuspiciousKey})의 유니크로 DB가 보장한다
	 */
	public static Notification operatorSuspicious(Event event, long operatorChatId) {
		return new Notification(NotificationType.OPERATOR_SUSPICIOUS, event, null, null, operatorChatId,
				operatorSuspiciousKey(event.getId()));
	}

	/** OPERATOR_SUSPICIOUS:&lt;event_id&gt; */
	public static String operatorSuspiciousKey(String eventId) {
		return NotificationType.OPERATOR_SUSPICIOUS.name() + ":" + eventId;
	}

	public Long getId() {
		return this.id;
	}

	public NotificationType getType() {
		return this.type;
	}

	public EventLevel getLevel() {
		return this.level;
	}

	public Event getEvent() {
		return this.event;
	}

	public Camera getCamera() {
		return this.camera;
	}

	public User getRecipient() {
		return this.recipient;
	}

	public Long getChatId() {
		return this.chatId;
	}

	public NotificationStatus getStatus() {
		return this.status;
	}

	public int getAttemptCount() {
		return this.attemptCount;
	}

	public LocalDateTime getNextAttemptAt() {
		return this.nextAttemptAt;
	}

	public LocalDateTime getSentAt() {
		return this.sentAt;
	}

	public String getLastError() {
		return this.lastError;
	}

	public String getDedupKey() {
		return this.dedupKey;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
