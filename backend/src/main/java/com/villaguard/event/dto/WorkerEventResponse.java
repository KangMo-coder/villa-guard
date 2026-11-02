package com.villaguard.event.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventStatus;

/** PATCH /api/events/{event_id} 응답: 갱신된 이벤트 (contracts 3.2, openapi WorkerEvent) */
public record WorkerEventResponse(String eventId, String cameraId, String zoneId, EventLevel level,
		EventAction action, EventStatus status, OffsetDateTime startedAt, OffsetDateTime endedAt,
		BigDecimal confidence, String modelVersion) {

	public static WorkerEventResponse from(Event event) {
		return new WorkerEventResponse(event.getId(), event.getCamera().getId(), event.getZone().getId(),
				event.getLevel(), event.getAction(), event.getStatus(), KstTime.toApi(event.getStartedAt()),
				KstTime.toApi(event.getEndedAt()), event.getConfidence(), event.getModelVersion());
	}

}
