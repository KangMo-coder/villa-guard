package com.villaguard.user;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 건물 (docs/schema.sql building). MVP는 건물 1개 고정이며 시드로 넣는다(D-03, A05는 Could).
 */
@Entity
@Table(name = "building")
public class Building {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 100)
	private String name;

	@Column(length = 255)
	private String address;

	/** DB 기본값(CURRENT_TIMESTAMP, 세션 시간대 KST)으로 채우고 저장 후 다시 읽는다 */
	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected Building() {
	}

	public Building(String name) {
		this(name, null);
	}

	public Building(String name, String address) {
		this.name = name;
		this.address = address;
	}

	public Long getId() {
		return this.id;
	}

	public String getName() {
		return this.name;
	}

	public String getAddress() {
		return this.address;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
