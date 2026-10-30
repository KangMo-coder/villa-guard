package com.villaguard.event;

/**
 * 오탐 신고 사유 (fp_report.reason, 화면 문서 U05).
 * docs/openapi.yaml ReportReason과 같은 값 (tables.md 3.11). 값이 바뀌면 CHECK와 함께 새 마이그레이션으로 바꾼다.
 */
public enum ReportReason {

	/** 입주민·가족 출입 */
	RESIDENT_ENTRY,

	/** 방문객·배달·택배 */
	VISITOR_DELIVERY,

	/** 시설 점검·관리 작업 */
	MAINTENANCE,

	/** 기타 */
	OTHER

}
