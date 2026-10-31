package com.villaguard.event;

import java.time.LocalDateTime;

import com.villaguard.common.jpa.AssignedIdEntity;
import com.villaguard.user.User;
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
 * 열람 기록 (docs/schema.sql event_view, D-08). 사용자별로 처음·마지막 열람 시각을 남긴다.
 * U04 진입은 열람만 기록하고 확인 상태는 바꾸지 않는다(D-08). 운영자 열람 = A07 진입.
 * 처음 열람은 DB 기본값으로 채우고, 다시 열람할 때 last_viewed_at을 바꾸는 처리는 BE-10에서 추가한다.
 */
@Entity
@Table(name = "event_view")
public class EventView extends AssignedIdEntity<EventViewId> {

	@EmbeddedId
	private EventViewId id;

	@MapsId("eventId")
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "event_id", columnDefinition = "char(36)")
	private Event event;

	@MapsId("userId")
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id")
	private User user;

	@Generated
	@Column(name = "first_viewed_at", nullable = false, updatable = false)
	private LocalDateTime firstViewedAt;

	/** 처음에는 DB 기본값. 다시 열람하면 갱신 (last_viewed_at >= first_viewed_at) */
	@Generated
	@Column(name = "last_viewed_at", nullable = false)
	private LocalDateTime lastViewedAt;

	protected EventView() {
	}

	public EventView(Event event, User user) {
		this.id = new EventViewId(event.getId(), user.getId());
		this.event = event;
		this.user = user;
	}

	public EventViewId getId() {
		return this.id;
	}

	public Event getEvent() {
		return this.event;
	}

	public User getUser() {
		return this.user;
	}

	public LocalDateTime getFirstViewedAt() {
		return this.firstViewedAt;
	}

	public LocalDateTime getLastViewedAt() {
		return this.lastViewedAt;
	}

}
