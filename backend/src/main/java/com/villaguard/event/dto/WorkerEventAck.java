package com.villaguard.event.dto;

import com.villaguard.event.Event;
import com.villaguard.event.EventStatus;

/** POST /api/events 응답 {event_id, status} (contracts 3.1, openapi WorkerEventAck). 201·200 모두 같은 모양 */
public record WorkerEventAck(String eventId, EventStatus status) {

	public static WorkerEventAck from(Event event) {
		return new WorkerEventAck(event.getId(), event.getStatus());
	}

}
