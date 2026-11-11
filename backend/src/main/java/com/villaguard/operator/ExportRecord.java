package com.villaguard.operator;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ResponseType;
import com.villaguard.event.VerdictType;

/**
 * 내보내기 한 행 (openapi ExportRecord, 화면 정의서 8.1, D-12). JSON은 이 이름 그대로 snake_case로 나간다.
 * CSV 열 순서도 {@link ExportZipWriter#CSV_COLUMNS}가 이 순서를 따른다.
 *
 * @param clipFile ZIP 안 클립 경로(clips/&lt;event_id&gt;.mp4). 동의 없음·준비 전·보관 만료면 null
 * @param clipStartedAt clipFile이 null이면 null
 * @param clipEndedAt clipFile이 null이면 null
 * @param rect 내보내는 시점의 영역 값
 * @param doorLockPoint 내보내는 시점의 값. 공용 영역은 없으면 null
 * @param userResponse 현재 응답(이벤트별 가장 최근). 없으면 null
 * @param reportReason 신고가 없거나 학습 활용 미동의면 null (D-11)
 * @param reportMemo 신고가 없거나 학습 활용 미동의면 null (D-11)
 * @param trainingConsent 신고가 없으면 false
 * @param operatorDecision DB operator_verdict.verdict
 * @param decisionBasis DB operator_verdict.note
 * @param reviewedAt 판정 시각(operator_verdict.created_at)
 */
public record ExportRecord(String eventId, String cameraId, String zoneId, EventLevel level, EventAction action,
		OffsetDateTime startedAt, OffsetDateTime endedAt, BigDecimal confidence, String modelVersion, String clipFile,
		OffsetDateTime clipStartedAt, OffsetDateTime clipEndedAt, ZoneType zoneType, RectDto rect,
		PointDto doorLockPoint, int cameraWidth, int cameraHeight, ResponseType userResponse,
		ReportReason reportReason, String reportMemo, boolean trainingConsent, VerdictType operatorDecision,
		String decisionBasis, OffsetDateTime reviewedAt) {

	/** 클립을 넣지 못했을 때(파일 없음): 클립 칸만 비운다 */
	ExportRecord withoutClip() {
		return new ExportRecord(eventId, cameraId, zoneId, level, action, startedAt, endedAt, confidence,
				modelVersion, null, null, null, zoneType, rect, doorLockPoint, cameraWidth, cameraHeight, userResponse,
				reportReason, reportMemo, trainingConsent, operatorDecision, decisionBasis, reviewedAt);
	}

}
