package com.villaguard.telegram;

import java.time.LocalDateTime;

import com.villaguard.common.jpa.AssignedIdEntity;
import com.villaguard.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 텔레그램 연결 코드 (docs/schema.sql telegram_link_code, 아키텍처 v0.3 흐름 C).
 * t.me 딥링크 start 파라미터로 쓰므로 64자 이하 영문·숫자·_·- 만 허용 (ck_tlc_code_format).
 * 발급·사용 처리와 '만료 전 한 번만 사용' 검증은 BE-9 텔레그램 계정 연결(서호진)에서 한다.
 */
@Entity
@Table(name = "telegram_link_code")
public class TelegramLinkCode extends AssignedIdEntity<String> {

	@Id
	@Column(length = 64)
	private String code;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private User user;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	/** created_at보다 뒤여야 함 (ck_tlc_expiry) */
	@Column(name = "expires_at", nullable = false)
	private LocalDateTime expiresAt;

	/** 한 번 쓰면 기록, 재사용 불가 */
	@Column(name = "used_at")
	private LocalDateTime usedAt;

	protected TelegramLinkCode() {
	}

	public TelegramLinkCode(String code, User user, LocalDateTime expiresAt) {
		this.code = code;
		this.user = user;
		this.expiresAt = expiresAt;
	}

	/** Persistable용 id (= code) */
	@Override
	public String getId() {
		return this.code;
	}

	public String getCode() {
		return this.code;
	}

	public User getUser() {
		return this.user;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

	public LocalDateTime getExpiresAt() {
		return this.expiresAt;
	}

	public LocalDateTime getUsedAt() {
		return this.usedAt;
	}

	/** 연결에 썼다고 기록한다. 이후 이 코드로는 연결하지 않는다 (tables.md 3.4) */
	public void markUsed(LocalDateTime now) {
		this.usedAt = now;
	}

}
