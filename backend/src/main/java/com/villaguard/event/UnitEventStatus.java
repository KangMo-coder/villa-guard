package com.villaguard.event;

/**
 * 한 세대에서 본 이벤트의 응답·신고·판정 상태 (D-06, D-07, D-08). U03 목록과 U04 상세가 같은 기준으로 쓴다.
 * <ul>
 * <li>응답·확인 완료는 세대 단위: 그 세대 사용자들의 가장 최근 응답</li>
 * <li>신고·판정은 이벤트 단위: 신고는 이벤트당 1건이라(D-07) 영역에 세대가 여러 개면 다른 세대가 낸 신고도 보인다</li>
 * </ul>
 * 다른 세대가 먼저 신고하면 이 세대는 응답할 수 없게 되고(응답 잠금은 이벤트 단위) confirmed는 false로 남는다.
 *
 * @param currentResponse 이 세대의 현재 응답. 없으면 null
 * @param report 이 이벤트의 오탐 신고. 없으면 null
 * @param verdict 이 이벤트의 운영자 판정. 없으면 null (주민에게 보여 줄 값은 {@link #visibleVerdict()})
 */
public record UnitEventStatus(UserResponse currentResponse, FpReport report, OperatorVerdict verdict) {

	/** 아무 기록도 없는 상태 */
	public static final UnitEventStatus EMPTY = new UnitEventStatus(null, null, null);

	/** 확인 완료(D-08) = 이 세대의 응답이 있음 */
	public boolean confirmed() {
		return this.currentResponse != null;
	}

	public ResponseType response() {
		return (this.currentResponse != null) ? this.currentResponse.getResponse() : null;
	}

	/** 오탐 신고 상태. 신고가 없으면 null */
	public ReportStatus reportStatus() {
		return (this.report != null) ? this.report.getStatus() : null;
	}

	/** 신고가 있으면 응답을 바꿀 수 없음 (D-06) */
	public boolean responseLocked() {
		return this.report != null;
	}

	/** 주민에게 보여 줄 판정. 신고 없는 이벤트를 운영자가 판정했어도 주민에게는 null (D-06) */
	public OperatorVerdict visibleVerdict() {
		return (this.report != null) ? this.verdict : null;
	}

	/** {@link #visibleVerdict()}의 판정 값 */
	public VerdictType visibleVerdictType() {
		OperatorVerdict visible = visibleVerdict();
		return (visible != null) ? visible.getVerdict() : null;
	}

}
