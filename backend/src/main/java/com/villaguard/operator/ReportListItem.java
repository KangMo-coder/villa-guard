package com.villaguard.operator;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.FpReport;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.VerdictType;
import com.villaguard.user.UnitRef;

/**
 * A08 신고 목록 한 줄 (openapi ReportListItem).
 *
 * @param units 영역의 대상 세대 (zone_unit)
 * @param startedAt 감지 시각
 * @param reporterUserId 신고자 = 신고에 연결된 NORMAL 응답의 사용자
 * @param createdAt 신고 접수 시각
 * @param verdict 판정 값. 검토 대기면 null
 */
public record ReportListItem(Long reportId, String eventId, String cameraId, String zoneId, String zoneName,
		List<UnitRef> units, EventLevel level, EventAction action, OffsetDateTime startedAt, ClipStatus clipStatus,
		ReportReason reason, String detail, boolean trainingConsent, ReportStatus status, Long reporterUserId,
		OffsetDateTime createdAt, VerdictType verdict) {

	static ReportListItem of(FpReport report, List<UnitRef> units, VerdictType verdict) {
		Event event = report.getEvent();
		return new ReportListItem(report.getId(), event.getId(), event.getCamera().getId(), event.getZone().getId(),
				event.getZone().getName(), units, event.getLevel(), event.getAction(),
				KstTime.toApi(event.getStartedAt()), event.getClipStatus(), report.getReason(), report.getDetail(),
				report.isTrainingConsent(), report.getStatus(), report.getResponse().getUser().getId(),
				KstTime.toApi(report.getCreatedAt()), verdict);
	}

}
