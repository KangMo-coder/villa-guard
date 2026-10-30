package com.villaguard.event;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * event_view 복합 기본키 (event_id, user_id)
 */
@Embeddable
public class EventViewId implements Serializable {

	@Column(name = "event_id", columnDefinition = "char(36)")
	private String eventId;

	@Column(name = "user_id")
	private Long userId;

	protected EventViewId() {
	}

	public EventViewId(String eventId, Long userId) {
		this.eventId = eventId;
		this.userId = userId;
	}

	public String getEventId() {
		return this.eventId;
	}

	public Long getUserId() {
		return this.userId;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof EventViewId other)) {
			return false;
		}
		return Objects.equals(this.eventId, other.eventId) && Objects.equals(this.userId, other.userId);
	}

	@Override
	public int hashCode() {
		return Objects.hash(this.eventId, this.userId);
	}

}
