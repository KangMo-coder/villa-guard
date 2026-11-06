package com.villaguard.operator;

import java.time.OffsetDateTime;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.VerdictType;

/**
 * 판정 저장 응답 (openapi VerdictResult).
 *
 * @param reportStatus 신고가 있으면 REVIEWED, 신고 없는 이벤트(A07 일반 판정)는 null
 */
public record VerdictResult(String eventId, VerdictDetail verdict, ReportStatus reportStatus) {

	static VerdictResult of(OperatorVerdict verdict, ReportStatus reportStatus) {
		return new VerdictResult(verdict.getEvent().getId(), VerdictDetail.from(verdict), reportStatus);
	}

	/** openapi VerdictDetail. 운영자 응답이라 operator_id에 값이 있다 */
	public record VerdictDetail(VerdictType verdict, String note, Long operatorId, OffsetDateTime createdAt) {

		static VerdictDetail from(OperatorVerdict verdict) {
			return new VerdictDetail(verdict.getVerdict(), verdict.getNote(), verdict.getOperator().getId(),
					KstTime.toApi(verdict.getCreatedAt()));
		}

	}

}
