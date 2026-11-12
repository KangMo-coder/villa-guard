package com.villaguard.event;

import java.time.LocalDateTime;

import com.villaguard.user.User;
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

/**
 * 주민 응답 이력 (docs/schema.sql user_response, D-06, D-08).
 * <ul>
 * <li>바꿀 때마다 행을 추가하고 같은 이벤트에서 id가 가장 큰 행이 현재 응답이다 (수정·삭제하지 않음)</li>
 * <li>신고가 생긴 뒤에는 추가 금지, NORMAL은 신고와 같은 트랜잭션에서만 저장 (tables.md 1.2).
 * 둘 다 EventResponseService(BE-10)가 이벤트 행을 잠근 뒤 확인한다</li>
 * </ul>
 */
@Entity
@Table(name = "user_response")
public class UserResponse {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "event_id", nullable = false, columnDefinition = "char(36)")
	private Event event;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private User user;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private ResponseType response;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected UserResponse() {
	}

	public UserResponse(Event event, User user, ResponseType response) {
		this.event = event;
		this.user = user;
		this.response = response;
	}

	public Long getId() {
		return this.id;
	}

	public Event getEvent() {
		return this.event;
	}

	public User getUser() {
		return this.user;
	}

	public ResponseType getResponse() {
		return this.response;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
