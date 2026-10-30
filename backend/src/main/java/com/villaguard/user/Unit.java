package com.villaguard.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * 세대 (docs/schema.sql unit, 건물 1 : N 세대).
 * BE-3에서는 /api/me에 필요한 컬럼만 매핑한다. 나머지 컬럼은 BE-7에서 채운다.
 */
@Entity
@Table(name = "unit")
public class Unit {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "building_id", nullable = false)
	private Building building;

	/** 예: 201호 */
	@Column(nullable = false, length = 20)
	private String name;

	protected Unit() {
	}

	public Unit(Building building, String name) {
		this.building = building;
		this.name = name;
	}

	public Long getId() {
		return this.id;
	}

	public Building getBuilding() {
		return this.building;
	}

	public String getName() {
		return this.name;
	}

}
