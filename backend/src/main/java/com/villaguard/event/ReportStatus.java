package com.villaguard.event;

/**
 * 오탐 신고 처리 상태 (fp_report.status). 판정 저장과 같은 트랜잭션에서 REVIEWED로 바꾼다 (BE-8, tables.md 1.2)
 */
public enum ReportStatus {

	/** 검토 대기 (A08 목록) */
	PENDING,

	/** 검토 완료 */
	REVIEWED

}
