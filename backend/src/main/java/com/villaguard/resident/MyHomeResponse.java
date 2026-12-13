package com.villaguard.resident;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.VerdictType;
import com.villaguard.telegram.TelegramLinkStatus;
import com.villaguard.user.MeResponse;

/**
 * U02 내 세대 현황 (openapi MyHome).
 *
 * @param unit 건물·세대 이름. GET /api/me의 unit과 같다
 * @param unconfirmedCount 우리 세대가 응답하지 않았고 오탐 신고도 없는 이벤트 수 (D-08)
 * @param recentEvents 최근 감지 순 최대 2개. GET /api/me/events의 항목과 같다. 없으면 빈 목록
 * @param latestReview 신고한 이벤트 중 가장 최근에 판정된 것. 없으면 null
 * @param unansweredEvents 최근 감지 순 미응답 이벤트 최대 3개. 없으면 빈 목록
 * @param telegram 텔레그램 연결 상태. GET /api/me/telegram과 같다
 */
public record MyHomeResponse(MeResponse.UnitInfo unit, long unconfirmedCount, List<MyEventItem> recentEvents,
		LatestReview latestReview, TelegramLinkStatus telegram, List<MyEventItem> unansweredEvents) {

	/**
	 * 최근 운영자 검토 결과 (openapi MyLatestReview). 판정 근거는 상세(U04)에서 본다.
	 *
	 * @param startedAt 감지 시각
	 * @param reviewedAt 판정 시각 (내보내기의 reviewed_at과 같은 값)
	 */
	public record LatestReview(String eventId, OffsetDateTime startedAt, String zoneName, VerdictType verdict,
			OffsetDateTime reviewedAt) {

		static LatestReview from(OperatorVerdict verdict) {
			return new LatestReview(verdict.getEvent().getId(), KstTime.toApi(verdict.getEvent().getStartedAt()),
					verdict.getEvent().getZone().getName(), verdict.getVerdict(),
					KstTime.toApi(verdict.getCreatedAt()));
		}

	}

}
