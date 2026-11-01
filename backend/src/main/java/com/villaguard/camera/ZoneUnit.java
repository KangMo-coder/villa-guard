package com.villaguard.camera;

import java.time.LocalDateTime;

import com.villaguard.common.jpa.AssignedIdEntity;
import com.villaguard.user.Unit;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 영역–세대 매핑 (docs/schema.sql zone_unit, N : M, D-04).
 * 이벤트 알림 대상과 주민의 이벤트 접근 권한은 이 매핑으로 정한다(D-05).
 * 공용(COMMON) 영역에는 매핑을 만들지 않는다 → 테이블을 넘나드는 규칙이라 BE-8 API에서 검증 (tables.md 1.2)
 */
@Entity
@Table(name = "zone_unit")
public class ZoneUnit extends AssignedIdEntity<ZoneUnitId> {

	@EmbeddedId
	private ZoneUnitId id;

	@MapsId("zoneId")
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "zone_id")
	private Zone zone;

	@MapsId("unitId")
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "unit_id")
	private Unit unit;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected ZoneUnit() {
	}

	public ZoneUnit(Zone zone, Unit unit) {
		this.id = new ZoneUnitId(zone.getId(), unit.getId());
		this.zone = zone;
		this.unit = unit;
	}

	public ZoneUnitId getId() {
		return this.id;
	}

	public Zone getZone() {
		return this.zone;
	}

	public Unit getUnit() {
		return this.unit;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
