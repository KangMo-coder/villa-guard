package com.villaguard.resident;

import java.time.OffsetDateTime;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UnitEventStatus;
import com.villaguard.event.VerdictType;

/**
 * U03 목록의 이벤트 한 줄 (openapi MyEventSummary).
 *
 * @param viewed 로그인한 사용자 본인이 상세(U04)를 연 적이 있는지 (D-08)
 * @param confirmed 우리 세대의 응답이 있는지 (D-08 세대 단위)
 * @param response 우리 세대 사용자들의 가장 최근 응답 (D-06). 없으면 null
 * @param reportStatus 이 이벤트의 오탐 신고 상태 (이벤트 단위, D-07). 없으면 null
 * @param verdict 오탐 신고에 대한 판정. 신고가 없거나 판정 전이면 null
 */
public record MyEventItem(String eventId, OffsetDateTime startedAt, String zoneId, String zoneName,
		EventLevel level, EventAction action, boolean viewed, boolean confirmed, ResponseType response,
		ReportStatus reportStatus, VerdictType verdict) {

	static MyEventItem of(Event event, boolean viewed, UnitEventStatus status) {
		return new MyEventItem(event.getId(), KstTime.toApi(event.getStartedAt()), event.getZone().getId(),
				event.getZone().getName(), event.getLevel(), event.getAction(), viewed, status.confirmed(),
				status.response(), status.reportStatus(), status.visibleVerdictType());
	}

}
