package com.villaguard.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.villaguard.camera.Camera;
import com.villaguard.camera.Zone;
import com.villaguard.common.jpa.AssignedIdEntity;
import com.villaguard.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/**
 * 감지 이벤트 (docs/schema.sql event, D-05, contracts 2장·3.1~3.3).
 * <ul>
 * <li>id는 워커가 만든 UUID v4 문자열 (멱등 처리 기준, contracts 1.4). 알림 링크 {FRONT_URL}/events/{id}에도 쓴다</li>
 * <li>대상 세대는 저장하지 않고 zone → zone_unit으로 정한다 (D-05)</li>
 * <li>클립 상태는 컬럼이 없고 clip_key·clip_deleted_at으로 계산한다 ({@link #getClipStatus()})</li>
 * </ul>
 * 수신·종료(BE-4), 클립 저장(BE-9), 운영자 확인(BE-8), 클립 보관 만료(BE-19)에서 상태를 바꾸는 메서드를 추가한다.
 */
@Entity
@Table(name = "event")
public class Event extends AssignedIdEntity<String> {

	/**
	 * DB 타입이 CHAR(36)이라 스키마 검증(ddl-auto=validate, DB 테스트)용으로 타입을 적어 둔다.
	 * 이 id를 참조하는 FK(@JoinColumn event_id)에도 같은 columnDefinition을 붙인다.
	 */
	@Id
	@Column(columnDefinition = "char(36)")
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "camera_id", nullable = false)
	private Camera camera;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "zone_id", nullable = false)
	private Zone zone;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private EventLevel level;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private EventAction action;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private EventStatus status = EventStatus.OPEN;

	/** 조건 충족 구간의 첫 구간 시작 (5분 재발송 제한 기준, D-10) */
	@Column(name = "started_at", nullable = false)
	private LocalDateTime startedAt;

	/** 마지막 감지 시각. PATCH로 한 번만 설정 (contracts 3.2) */
	@Column(name = "ended_at")
	private LocalDateTime endedAt;

	/** 백엔드 수신 시각. DB 기본값으로 채움 (지연 도착 'N분 전 감지', D-10) */
	@Generated
	@Column(name = "received_at", nullable = false, updatable = false)
	private LocalDateTime receivedAt;

	/** 0~1, 구간 최댓값. 운영자 화면에만 표시 */
	@Column(nullable = false, precision = 4, scale = 3)
	private BigDecimal confidence;

	@Column(name = "model_version", nullable = false, length = 50)
	private String modelVersion;

	/** 워커가 보낸 디버그 정보 JSON 원문. 검증·표시하지 않는다 (contracts 3.1) */
	@Column(columnDefinition = "json")
	private String debug;

	/** 저장소 내부 키. API에는 만료되는 재생 URL로만 내려준다 (contracts 3.3) */
	@Column(name = "clip_key", length = 255)
	private String clipKey;

	/** started_at − 5초 */
	@Column(name = "clip_started_at")
	private LocalDateTime clipStartedAt;

	/** ended_at + 5초 */
	@Column(name = "clip_ended_at")
	private LocalDateTime clipEndedAt;

	@Column(name = "clip_size_bytes")
	private Integer clipSizeBytes;

	@Column(name = "clip_uploaded_at")
	private LocalDateTime clipUploadedAt;

	/** [Should] 30일 보관 후 삭제 시각 (D-11) */
	@Column(name = "clip_deleted_at")
	private LocalDateTime clipDeletedAt;

	/** 운영자 처리 상태 (D-08: 주민 확인 상태와 별도). 시각과 처리자는 함께 존재 */
	@Column(name = "operator_checked_at")
	private LocalDateTime operatorCheckedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "operator_checked_by")
	private User operatorCheckedBy;

	@Generated(event = { EventType.INSERT, EventType.UPDATE })
	@Column(name = "updated_at", nullable = false)
	private LocalDateTime updatedAt;

	protected Event() {
	}

	/** 워커 이벤트 POST(contracts 3.1)로 새 이벤트를 만든다. 상태는 OPEN */
	public Event(String id, Camera camera, Zone zone, EventLevel level, EventAction action, LocalDateTime startedAt,
			BigDecimal confidence, String modelVersion, String debug) {
		this.id = id;
		this.camera = camera;
		this.zone = zone;
		this.level = level;
		this.action = action;
		this.startedAt = startedAt;
		this.confidence = confidence;
		this.modelVersion = modelVersion;
		this.debug = debug;
	}

	/** 종료됨 (ended_at 있음) */
	public boolean isEnded() {
		return this.status == EventStatus.ENDED;
	}

	/**
	 * 종료한다 (contracts 3.2). ended_at은 마지막 감지 시각이며 한 번만 설정한다.
	 * 이미 종료됐는지, started_at보다 앞서는지는 부르는 쪽(EventIngestService)이 먼저 확인한다.
	 */
	public void end(LocalDateTime endedAt) {
		this.endedAt = endedAt;
		this.status = EventStatus.ENDED;
	}

	/**
	 * confidence는 구간 최댓값이라 저장된 값보다 클 때만 갱신한다 (contracts 3.2).
	 * 워커 outbox 재전송으로 순서가 뒤바뀌어 작은 값이 나중에 올 수 있기 때문이다. 같거나 작으면 그대로 둔다.
	 * 비교는 DB 정밀도(소수 셋째 자리)로 맞춘 값으로 한다.
	 * @return 갱신했으면 true
	 */
	public boolean raiseConfidence(BigDecimal confidence) {
		if (confidence.compareTo(this.confidence) <= 0) {
			return false;
		}
		this.confidence = confidence;
		return true;
	}

	/**
	 * CAUTION → SUSPECT 등급 상향 (contracts 2장·3.2). 등급은 올리기만 하고 action은 상향과 함께만 바꾼다.
	 * 지금 CAUTION이고 진행 중인지, action이 SUSPECT 기본 행동인지는 부르는 쪽(EventIngestService)이 먼저 확인한다.
	 */
	public void upgradeToSuspect(EventAction action) {
		this.level = EventLevel.SUSPECT;
		this.action = action;
	}

	/**
	 * A07 운영자 확인 처리 (D-08: 주민 확인 상태와 별도). 이미 확인했으면 처음 확인한 시각·사람을 그대로 둔다(멱등).
	 *
	 * @return 이번 호출로 처음 확인했으면 true
	 */
	public boolean markChecked(User operator, LocalDateTime now) {
		if (this.operatorCheckedAt != null) {
			return false;
		}
		this.operatorCheckedAt = now;
		this.operatorCheckedBy = operator;
		return true;
	}

	/**
	 * 워커가 올린 클립을 기록한다 (BE-9, contracts 3.3). 같은 이벤트에 다시 올리면 모든 값을 새 클립 값으로 덮어쓴다.
	 * clip_key와 clip_uploaded_at은 함께 채운다 (CHECK ck_event_clip_pair).
	 * 파일을 새로 저장했으므로 보관 만료 표시(clip_deleted_at)가 있었다면 지운다. 저장소에 파일이 다시 있기 때문이다.
	 * 이벤트 상태(OPEN·ENDED)와 관계없이 받는다 (contracts 3.3).
	 */
	public void attachClip(String clipKey, LocalDateTime clipStartedAt, LocalDateTime clipEndedAt, int clipSizeBytes,
			LocalDateTime uploadedAt) {
		this.clipKey = clipKey;
		this.clipStartedAt = clipStartedAt;
		this.clipEndedAt = clipEndedAt;
		this.clipSizeBytes = clipSizeBytes;
		this.clipUploadedAt = uploadedAt;
		this.clipDeletedAt = null;
	}

	/**
	 * 보관 기간이 끝나 파일을 지워야 하는 클립인지 ([Should] 30일 삭제, D-11, BE-19).
	 * 클립이 있고, 아직 지우지 않았고, 업로드 시각이 cutoff 이전이면 true.
	 * 대상을 고른 뒤 다시 올라온 클립은 업로드 시각이 새로워져서 false가 된다.
	 *
	 * @param cutoff 지금 − 보관 기간
	 */
	public boolean isClipRetentionExpired(LocalDateTime cutoff) {
		return this.clipKey != null && this.clipDeletedAt == null && !this.clipUploadedAt.isAfter(cutoff);
	}

	/**
	 * 보관 기간이 끝나 저장소의 클립 파일을 지웠음을 기록한다 ([Should] 30일 삭제, D-11, BE-19).
	 * 행과 clip_key·업로드 정보는 남긴다(tables.md 3.3 "행은 남김"). 클립 상태는 EXPIRED가 된다
	 */
	public void markClipDeleted(LocalDateTime deletedAt) {
		this.clipDeletedAt = deletedAt;
	}

	/** 클립 상태 (openapi ClipStatus). 보관 만료가 업로드 여부보다 먼저다 */
	public ClipStatus getClipStatus() {
		if (this.clipDeletedAt != null) {
			return ClipStatus.EXPIRED;
		}
		return (this.clipKey != null) ? ClipStatus.READY : ClipStatus.PREPARING;
	}

	public String getId() {
		return this.id;
	}

	public Camera getCamera() {
		return this.camera;
	}

	public Zone getZone() {
		return this.zone;
	}

	public EventLevel getLevel() {
		return this.level;
	}

	public EventAction getAction() {
		return this.action;
	}

	public EventStatus getStatus() {
		return this.status;
	}

	public LocalDateTime getStartedAt() {
		return this.startedAt;
	}

	public LocalDateTime getEndedAt() {
		return this.endedAt;
	}

	public LocalDateTime getReceivedAt() {
		return this.receivedAt;
	}

	public BigDecimal getConfidence() {
		return this.confidence;
	}

	public String getModelVersion() {
		return this.modelVersion;
	}

	public String getDebug() {
		return this.debug;
	}

	public String getClipKey() {
		return this.clipKey;
	}

	public LocalDateTime getClipStartedAt() {
		return this.clipStartedAt;
	}

	public LocalDateTime getClipEndedAt() {
		return this.clipEndedAt;
	}

	public Integer getClipSizeBytes() {
		return this.clipSizeBytes;
	}

	public LocalDateTime getClipUploadedAt() {
		return this.clipUploadedAt;
	}

	public LocalDateTime getClipDeletedAt() {
		return this.clipDeletedAt;
	}

	public LocalDateTime getOperatorCheckedAt() {
		return this.operatorCheckedAt;
	}

	public User getOperatorCheckedBy() {
		return this.operatorCheckedBy;
	}

	public LocalDateTime getUpdatedAt() {
		return this.updatedAt;
	}

}
