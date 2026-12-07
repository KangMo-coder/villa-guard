package com.villaguard.user;

import java.time.LocalDateTime;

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
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/**
 * 사용자 (docs/schema.sql users). 계정은 운영자가 발급하고 회원가입은 없다(D-09).
 * 세대 1 : 사용자 N이지만 MVP는 세대당 대표 계정 1개만 발급한다(D-09). 운영자는 세대가 없다.
 * 텔레그램 연결·해제(BE-9)와 주의 알림 설정(U07)을 바꾸는 메서드는 각 기능 작업(BE-9, BE-14)에서 추가했다.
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

	/** BCrypt 해시 (D-09). 응답에 넣지 않는다. DB 타입이 CHAR(60)이라 스키마 검증용으로 타입을 적어 둔다 */
	@Column(name = "password_hash", nullable = false, columnDefinition = "char(60)")
	private String passwordHash;

	/** JWT에 담아 요청마다 비교. 올리면 기존 토큰이 모두 무효 (D-09 강제 만료) */
	@Column(name = "token_version", nullable = false)
	private int tokenVersion;

	/** 텔레그램 연결 시 저장, 해제 시 null (BE-9). 연결 시각과 함께만 존재 (ck_users_telegram_pair) */
	@Column(name = "telegram_chat_id", unique = true)
	private Long telegramChatId;

	@Column(name = "telegram_linked_at")
	private LocalDateTime telegramLinkedAt;

	/** [Should] U07 주의 알림 수신 여부, 기본 OFF (D-10) */
	@Column(name = "caution_alert_enabled", nullable = false)
	private boolean cautionAlertEnabled;

	/** DB 기본값으로 채움 */
	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	/** DB가 INSERT·UPDATE 때 채움 (ON UPDATE CURRENT_TIMESTAMP) */
	@Generated(event = { EventType.INSERT, EventType.UPDATE })
	@Column(name = "updated_at", nullable = false)
	private LocalDateTime updatedAt;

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

	/**
	 * 텔레그램 계정을 연결한다 (BE-9, 아키텍처 흐름 C). chat_id와 연결 시각은 함께만 있다(ck_users_telegram_pair).
	 * 한 텔레그램 계정은 한 사용자에만 연결된다(uk_users_telegram_chat_id). 연결 코드 확인은 호출하는 쪽에서 한다.
	 */
	public void linkTelegram(long chatId, LocalDateTime linkedAt) {
		this.telegramChatId = chatId;
		this.telegramLinkedAt = linkedAt;
	}

	/** 텔레그램 연결을 해제한다 (BE-9, U07). 이후 알림은 발송 직전 확인에서 걸러진다(tables.md 3.13) */
	public void unlinkTelegram() {
		this.telegramChatId = null;
		this.telegramLinkedAt = null;
	}

	/** 주의 알림 수신을 켜거나 끈다 (U07, D-10). 켜면 CAUTION 이벤트도 알림 대상이 된다(BE-4 알림 대상 결정) */
	public void changeCautionAlertEnabled(boolean enabled) {
		this.cautionAlertEnabled = enabled;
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

	public Long getTelegramChatId() {
		return this.telegramChatId;
	}

	public LocalDateTime getTelegramLinkedAt() {
		return this.telegramLinkedAt;
	}

	public boolean isCautionAlertEnabled() {
		return this.cautionAlertEnabled;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

	public LocalDateTime getUpdatedAt() {
		return this.updatedAt;
	}

}
