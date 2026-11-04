package com.villaguard.notification;

import java.time.LocalDateTime;

import com.villaguard.camera.Camera;
import com.villaguard.event.Event;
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

	/** 같은 작업이 두 번 생기지 않게 하는 키. 예: RESIDENT_INTRUSION:&lt;event_id&gt;:&lt;user_id&gt; */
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
	 */
	public static Notification residentIntrusion(Event event, User recipient) {
		return new Notification(NotificationType.RESIDENT_INTRUSION, event, null, recipient,
				recipient.getTelegramChatId(),
				NotificationType.RESIDENT_INTRUSION.name() + ":" + event.getId() + ":" + recipient.getId());
	}

	public Long getId() {
		return this.id;
	}

	public NotificationType getType() {
		return this.type;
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
