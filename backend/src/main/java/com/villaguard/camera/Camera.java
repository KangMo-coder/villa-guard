package com.villaguard.camera;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import com.villaguard.common.jpa.AssignedIdEntity;
import com.villaguard.user.Building;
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

/**
 * 카메라 (docs/schema.sql camera, contracts 3.4~3.6, D-10, D-16).
 * id는 워커가 쓰는 camera_id 문자열을 그대로 쓴다(예: cam-01). Must 단계는 시드로만 넣는다(A05는 Could).
 * 수신 상태 컬럼은 BE-9 끊김 감지(서호진), 스냅샷 컬럼은 Should(contracts 3.6)에서 바꾼다.
 */
@Entity
@Table(name = "camera")
public class Camera extends AssignedIdEntity<String> {

	@Id
	@Column(length = 64)
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "building_id", nullable = false)
	private Building building;

	@Column(nullable = false, length = 100)
	private String name;

	/** RTSP 주소. 워커만 쓰며 주민·운영자 API에 내보내지 않는다 */
	@Column(name = "stream_url", length = 500)
	private String streamUrl;

	/** 원본 프레임 해상도. 워커가 정규화 좌표에 곱한다 (D-16) */
	@Column(nullable = false)
	private int width;

	@Column(nullable = false)
	private int height;

	/** 영역이 바뀔 때 갱신 → 워커가 5분마다 비교 (contracts 3.4). 처음에는 DB 기본값 */
	@Generated
	@Column(name = "config_updated_at", nullable = false)
	private LocalDateTime configUpdatedAt;

	/** [Should] 마지막 스냅샷 1장의 저장소 키 (contracts 3.6) */
	@Column(name = "snapshot_key", length = 255)
	private String snapshotKey;

	@Column(name = "snapshot_captured_at")
	private LocalDateTime snapshotCapturedAt;

	/** null = heartbeat를 한 번도 받지 않음 → '미연결' 표시만 (D-10) */
	@Column(name = "last_heartbeat_at")
	private LocalDateTime lastHeartbeatAt;

	@Column(name = "last_frame_at")
	private LocalDateTime lastFrameAt;

	@Column(name = "null_frame_since")
	private LocalDateTime nullFrameSince;

	@Column(name = "last_fps", precision = 5, scale = 2)
	private BigDecimal lastFps;

	@Column(name = "worker_version", length = 30)
	private String workerVersion;

	@Enumerated(EnumType.STRING)
	@Column(name = "health_status", nullable = false, length = 10)
	private CameraHealthStatus healthStatus = CameraHealthStatus.NORMAL;

	@Enumerated(EnumType.STRING)
	@Column(name = "down_reason", length = 20)
	private CameraDownReason downReason;

	@Column(name = "health_changed_at")
	private LocalDateTime healthChangedAt;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected Camera() {
	}

	public Camera(String id, Building building, String name, int width, int height) {
		this.id = id;
		this.building = building;
		this.name = name;
		this.width = width;
		this.height = height;
	}

	/**
	 * 감시영역이 바뀌었음을 워커에 알린다 (contracts 3.4: 워커가 5분마다 updated_at을 비교해 바뀌면 영역 교체).
	 * DATETIME이 초 단위라 같은 초에 두 번 바뀌면 값이 같아져 워커가 두 번째 변경을 놓칠 수 있다.
	 * 그래서 이전 값보다 항상 1초 이상 뒤가 되게 한다.
	 */
	public void touchConfig(LocalDateTime now) {
		LocalDateTime next = now.truncatedTo(ChronoUnit.SECONDS);
		if (this.configUpdatedAt != null && !next.isAfter(this.configUpdatedAt)) {
			next = this.configUpdatedAt.plusSeconds(1);
		}
		this.configUpdatedAt = next;
	}

	public String getId() {
		return this.id;
	}

	public Building getBuilding() {
		return this.building;
	}

	public String getName() {
		return this.name;
	}

	public String getStreamUrl() {
		return this.streamUrl;
	}

	public int getWidth() {
		return this.width;
	}

	public int getHeight() {
		return this.height;
	}

	public LocalDateTime getConfigUpdatedAt() {
		return this.configUpdatedAt;
	}

	public String getSnapshotKey() {
		return this.snapshotKey;
	}

	public LocalDateTime getSnapshotCapturedAt() {
		return this.snapshotCapturedAt;
	}

	public LocalDateTime getLastHeartbeatAt() {
		return this.lastHeartbeatAt;
	}

	public LocalDateTime getLastFrameAt() {
		return this.lastFrameAt;
	}

	public LocalDateTime getNullFrameSince() {
		return this.nullFrameSince;
	}

	public BigDecimal getLastFps() {
		return this.lastFps;
	}

	public String getWorkerVersion() {
		return this.workerVersion;
	}

	public CameraHealthStatus getHealthStatus() {
		return this.healthStatus;
	}

	public CameraDownReason getDownReason() {
		return this.downReason;
	}

	public LocalDateTime getHealthChangedAt() {
		return this.healthChangedAt;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
