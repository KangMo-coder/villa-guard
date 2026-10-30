package com.villaguard.camera;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * zone_unit 복합 기본키 (zone_id, unit_id)
 */
@Embeddable
public class ZoneUnitId implements Serializable {

	@Column(name = "zone_id", length = 64)
	private String zoneId;

	@Column(name = "unit_id")
	private Long unitId;

	protected ZoneUnitId() {
	}

	public ZoneUnitId(String zoneId, Long unitId) {
		this.zoneId = zoneId;
		this.unitId = unitId;
	}

	public String getZoneId() {
		return this.zoneId;
	}

	public Long getUnitId() {
		return this.unitId;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof ZoneUnitId other)) {
			return false;
		}
		return Objects.equals(this.zoneId, other.zoneId) && Objects.equals(this.unitId, other.unitId);
	}

	@Override
	public int hashCode() {
		return Objects.hash(this.zoneId, this.unitId);
	}

}
