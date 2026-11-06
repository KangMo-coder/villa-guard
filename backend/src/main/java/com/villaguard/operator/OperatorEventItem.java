package com.villaguard.operator;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventStatus;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.VerdictType;
import com.villaguard.user.UnitRef;

/**
 * A07 운영자 이벤트 목록 한 줄 (openapi OperatorEventSummary). 칸 이름은 U03 목록(MyEventSummary)·상세(EventDetail)와 맞춘다.
 * 서로 다른 상태 4가지를 따로 준다 (화면 정의서 v0.6 A07): 운영자 본인 열람(viewed), 주민 응답(confirmed·response),
 * 오탐 신고·판정(report_status·verdict), 운영자 확인(operator_checked_at).
 *
 * @param units 대상 세대. 공용 영역은 빈 배열 (주민 노출·알림 제외)
 * @param confidence 모델 신뢰도 0~1 (운영자에게만). 끝의 0은 뺀다(0.900 → 0.9)
 * @param viewed 운영자 본인이 상세를 연 적이 있는지 ('미열람 / 열람 완료')
 * @param confirmed 주민 응답이 있는지 ('미확인 / 확인 완료'). 공용 영역은 항상 false
 * @param response 현재 응답(이벤트에서 id가 가장 큰 응답). 없으면 null
 * @param reportStatus 오탐 신고 상태. 신고가 없으면 null
 * @param verdict 운영자 판정. 신고 없는 이벤트(A07 일반 판정)도 판정했으면 값이 있다
 * @param operatorCheckedAt 운영자 확인 처리 시각. 확인 전이면 null
 */
public record OperatorEventItem(String eventId, String cameraId, String zoneId, String zoneName, ZoneType zoneType,
		List<UnitRef> units, EventLevel level, EventAction action, EventStatus status, OffsetDateTime startedAt,
		OffsetDateTime endedAt, BigDecimal confidence, ClipStatus clipStatus, boolean viewed, boolean confirmed,
		ResponseType response, ReportStatus reportStatus, VerdictType verdict, OffsetDateTime operatorCheckedAt) {

	static OperatorEventItem of(Event event, List<UnitRef> units, boolean viewed, ResponseType response,
			ReportStatus reportStatus, VerdictType verdict) {
		return new OperatorEventItem(event.getId(), event.getCamera().getId(), event.getZone().getId(),
				event.getZone().getName(), event.getZone().getType(), units, event.getLevel(), event.getAction(),
				event.getStatus(), KstTime.toApi(event.getStartedAt()), KstTime.toApi(event.getEndedAt()),
				event.getConfidence().stripTrailingZeros(), event.getClipStatus(), viewed, response != null, response, reportStatus,
				verdict, KstTime.toApi(event.getOperatorCheckedAt()));
	}

}
