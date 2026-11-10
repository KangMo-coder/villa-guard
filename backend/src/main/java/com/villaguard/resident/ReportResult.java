package com.villaguard.resident;

import com.villaguard.event.FpReport;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.UserResponse;
import com.villaguard.event.dto.EventDetail.CurrentResponse;
import com.villaguard.event.dto.EventDetail.ReportDetail;

/**
 * U05 오탐 신고 결과 (openapi ReportResult). U06(접수 결과)에 그대로 쓴다.
 * 주민 응답이라 report.reporter_user_id는 상세(U04)와 같은 기준으로 null이다. 본인 id는 current_response.user_id에 있다.
 */
public record ReportResult(String eventId, boolean confirmed, CurrentResponse currentResponse,
		boolean responseLocked, ReportStatus reportStatus, ReportDetail report) {

	static ReportResult of(UserResponse normal, FpReport report) {
		return new ReportResult(report.getEvent().getId(), true, CurrentResponse.from(normal), true,
				report.getStatus(), ReportDetail.from(report, false));
	}

}
