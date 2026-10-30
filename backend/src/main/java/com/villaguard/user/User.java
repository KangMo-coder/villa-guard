package com.villaguard.user;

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

/**
 * 사용자 (docs/schema.sql users). 계정은 운영자가 발급하고 회원가입은 없다(D-09).
 * BE-3에서는 로그인·JWT·/api/me에 필요한 컬럼만 매핑한다.
 * 텔레그램 연결·알림 설정·생성 시각 컬럼은 BE-7(엔티티)과 각 기능 작업에서 채운다.
 */
@Entity
@Table(name = "users")
public class User {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** 주민의 세대. 운영자는 null (ck_users_role_unit) */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "unit_id")
	private Unit unit;

	/** 세대를 불러오지 않고 id만 쓰기 위한 읽기 전용 매핑 (로그인 응답·JWT 인증) */
	@Column(name = "unit_id", insertable = false, updatable = false)
	private Long unitId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Role role;

	@Column(name = "login_id", nullable = false, length = 50, unique = true)
	private String loginId;

	/** BCrypt 해시 (D-09). 응답에 넣지 않는다 */
	@Column(name = "password_hash", nullable = false, length = 60)
	private String passwordHash;

	/** JWT에 담아 요청마다 비교. 올리면 기존 토큰이 모두 무효 (D-09 강제 만료) */
	@Column(name = "token_version", nullable = false)
	private int tokenVersion;

	protected User() {
	}

	public User(Unit unit, Role role, String loginId, String passwordHash) {
		this.unit = unit;
		this.unitId = (unit != null) ? unit.getId() : null;
		this.role = role;
		this.loginId = loginId;
		this.passwordHash = passwordHash;
	}

	/** 기존 토큰을 모두 무효로 만든다 (운영자 강제 만료, 시연 후 정리 등) */
	public void expireTokens() {
		this.tokenVersion++;
	}

	public Long getId() {
		return this.id;
	}

	public Unit getUnit() {
		return this.unit;
	}

	public Long getUnitId() {
		return this.unitId;
	}

	public Role getRole() {
		return this.role;
	}

	public String getLoginId() {
		return this.loginId;
	}

	public String getPasswordHash() {
		return this.passwordHash;
	}

	public int getTokenVersion() {
		return this.tokenVersion;
	}

}
