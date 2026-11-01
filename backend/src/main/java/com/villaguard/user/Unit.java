package com.villaguard.user;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 세대 (docs/schema.sql unit, 건물 1 : N 세대).
 * 같은 건물 안에서 이름(예: 201호)은 겹치지 않는다(uk_unit_building_name).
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

	/** DB 기본값으로 채움 */
	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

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

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
