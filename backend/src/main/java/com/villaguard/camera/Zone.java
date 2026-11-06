package com.villaguard.camera;

import java.time.LocalDateTime;

import com.villaguard.common.jpa.AssignedIdEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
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
 * 감시영역 (docs/schema.sql zone, 카메라 1 : N 영역, D-04, D-16).
 * id는 워커가 쓰는 zone_id 문자열을 그대로 쓴다(예: zone-201-door).
 * 대상 세대는 zone_unit으로 정한다(D-05). 생성·수정 API는 BE-8(Should).
 */
@Entity
@Table(name = "zone")
public class Zone extends AssignedIdEntity<String> {

	@Id
	@Column(length = 64)
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "camera_id", nullable = false)
	private Camera camera;

	/** 화면 표시용 위치 이름 (예: 201호 현관) */
	@Column(nullable = false, length = 100)
	private String name;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private ZoneType type;

	@Embedded
	private NormalizedRect rect;

	/** PRIVATE는 필수, COMMON은 null 가능 (D-16) */
	@Embedded
	private DoorLockPoint doorLockPoint;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	@Generated(event = { EventType.INSERT, EventType.UPDATE })
	@Column(name = "updated_at", nullable = false)
	private LocalDateTime updatedAt;

	protected Zone() {
	}

	public Zone(String id, Camera camera, String name, ZoneType type, NormalizedRect rect,
			DoorLockPoint doorLockPoint) {
		this.id = id;
		this.camera = camera;
		this.name = name;
		this.type = type;
		this.rect = rect;
		this.doorLockPoint = doorLockPoint;
	}

	/**
	 * A06 영역 수정. id와 카메라는 바꾸지 않는다(워커 이벤트·로컬 설정이 id로 영역을 가리킴).
	 * 대상 세대(zone_unit)는 ZoneService에서 따로 바꾼다.
	 */
	public void update(String name, ZoneType type, NormalizedRect rect, DoorLockPoint doorLockPoint) {
		this.name = name;
		this.type = type;
		this.rect = rect;
		this.doorLockPoint = doorLockPoint;
	}

	public String getId() {
		return this.id;
	}

	public Camera getCamera() {
		return this.camera;
	}

	public String getName() {
		return this.name;
	}

	public ZoneType getType() {
		return this.type;
	}

	public NormalizedRect getRect() {
		return this.rect;
	}

	public DoorLockPoint getDoorLockPoint() {
		return this.doorLockPoint;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

	public LocalDateTime getUpdatedAt() {
		return this.updatedAt;
	}

}
