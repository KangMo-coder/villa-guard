package com.villaguard.event.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.clip.ClipUrlIssuer.ClipUrl;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventStatus;
import com.villaguard.event.EventView;
import com.villaguard.event.FpReport;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UserResponse;
import com.villaguard.event.VerdictType;
import com.villaguard.user.UnitRef;

/**
 * U04·A07·A08 이벤트 상세 (openapi EventDetail, BE-10). 주민·운영자가 같이 쓰고 역할별로 값이 다르다.
 * <ul>
 * <li>운영자 전용 값(confidence, model_version, operator_checked_at, report.reporter_user_id, verdict.operator_id)은
 * 주민에게 null (D-05)</li>
 * <li>응답·확인 완료: 주민은 세대 기준, 운영자는 이벤트 기준. 신고·응답 잠금은 이벤트 기준 (D-06, D-07, D-08)</li>
 * <li>판정: 운영자는 항상, 주민은 오탐 신고가 있는 이벤트만 (부르는 쪽에서 골라 넘긴다)</li>
 * </ul>
 *
 * @param units 영역에 매핑된 세대. 공용 영역은 빈 배열
 * @param clipUrl 재생 URL. 클립이 READY일 때만 값이 있다 (BE-9 ClipUrlIssuer)
 * @param myView 로그인한 사용자 본인의 열람 기록 (이번 호출로 갱신된 값)
 * @param confirmed 응답이 있는지 (주민은 우리 세대, 운영자는 이벤트 전체)
 * @param responseLocked 오탐 신고가 있어 응답을 바꿀 수 없는지 (이벤트 단위)
 * @param repeatAnalysis 반복 이벤트 분석 (D-15, BE-11). 모양이 정해지기 전까지 null
 */
public record EventDetail(String eventId, String cameraId, String zoneId, String zoneName, ZoneType zoneType,
		List<UnitRef> units, EventLevel level, EventAction action, EventStatus status, OffsetDateTime startedAt,
		OffsetDateTime endedAt, OffsetDateTime receivedAt, BigDecimal confidence, String modelVersion,
		ClipStatus clipStatus, String clipUrl, OffsetDateTime clipUrlExpiresAt, MyView myView, boolean confirmed,
		CurrentResponse currentResponse, boolean responseLocked, ReportStatus reportStatus, ReportDetail report,
		VerdictDetail verdict, OffsetDateTime operatorCheckedAt, Object repeatAnalysis) {

	/**
	 * @param currentResponse 현재 응답 (주민은 세대 기준, 운영자는 이벤트 기준). 없으면 null
	 * @param report 이 이벤트의 오탐 신고. 없으면 null
	 * @param verdict 보여 줄 판정. 없거나 주민에게 보이지 않으면 null
	 * @param clipUrl 재생 URL. 없으면 null
	 * @param operatorView 운영자가 보는 응답인지 (운영자 전용 값을 채울지)
	 */
	public static EventDetail of(Event event, List<UnitRef> units, EventView view, UserResponse currentResponse,
			FpReport report, OperatorVerdict verdict, ClipUrl clipUrl, boolean operatorView) {
		return new EventDetail(event.getId(), event.getCamera().getId(), event.getZone().getId(),
				event.getZone().getName(), event.getZone().getType(), units, event.getLevel(), event.getAction(),
				event.getStatus(), KstTime.toApi(event.getStartedAt()), KstTime.toApi(event.getEndedAt()),
				KstTime.toApi(event.getReceivedAt()),
				operatorView ? event.getConfidence().stripTrailingZeros() : null,
				operatorView ? event.getModelVersion() : null, event.getClipStatus(),
				(clipUrl != null) ? clipUrl.url() : null, (clipUrl != null) ? clipUrl.expiresAt() : null,
				MyView.from(view), currentResponse != null, CurrentResponse.from(currentResponse), report != null,
				(report != null) ? report.getStatus() : null, ReportDetail.from(report, operatorView),
				VerdictDetail.from(verdict, operatorView),
				operatorView ? KstTime.toApi(event.getOperatorCheckedAt()) : null, null);
	}

	/** openapi EventDetail.my_view */
	public record MyView(OffsetDateTime firstViewedAt, OffsetDateTime lastViewedAt) {

		static MyView from(EventView view) {
			return new MyView(KstTime.toApi(view.getFirstViewedAt()), KstTime.toApi(view.getLastViewedAt()));
		}

	}

	/**
	 * 현재 응답 (openapi CurrentResponse). U04 상세·응답 저장·신고 결과가 같이 쓴다.
	 *
	 * @param userId 응답한 사용자 (주민에게도 보인다. 주민 상세에서는 같은 세대 사용자)
	 */
	public record CurrentResponse(ResponseType response, Long userId, OffsetDateTime createdAt) {

		/** 응답이 없으면 null */
		public static CurrentResponse from(UserResponse response) {
			if (response == null) {
				return null;
			}
			return new CurrentResponse(response.getResponse(), response.getUser().getId(),
					KstTime.toApi(response.getCreatedAt()));
		}

	}

	/**
	 * 오탐 신고 내용 (openapi ReportDetail). U04 상세·신고 결과(U06)가 같이 쓴다.
	 *
	 * @param reporterUserId 신고자. 운영자에게만 값이 있다
	 */
	public record ReportDetail(Long reportId, ReportReason reason, String detail, boolean trainingConsent,
			ReportStatus status, Long reporterUserId, OffsetDateTime createdAt) {

		/** 신고가 없으면 null */
		public static ReportDetail from(FpReport report, boolean operatorView) {
			if (report == null) {
				return null;
			}
			return new ReportDetail(report.getId(), report.getReason(), report.getDetail(),
					report.isTrainingConsent(), report.getStatus(),
					operatorView ? report.getResponse().getUser().getId() : null,
					KstTime.toApi(report.getCreatedAt()));
		}

	}

	/**
	 * 운영자 판정 (openapi VerdictDetail). 판정 근거(note)는 신고한 주민에게도 보인다(화면 정의서 v0.6).
	 *
	 * @param operatorId 판정한 운영자. 운영자에게만 값이 있다
	 */
	public record VerdictDetail(VerdictType verdict, String note, Long operatorId, OffsetDateTime createdAt) {

		static VerdictDetail from(OperatorVerdict verdict, boolean operatorView) {
			if (verdict == null) {
				return null;
			}
			return new VerdictDetail(verdict.getVerdict(), verdict.getNote(),
					operatorView ? verdict.getOperator().getId() : null, KstTime.toApi(verdict.getCreatedAt()));
		}

	}

}
