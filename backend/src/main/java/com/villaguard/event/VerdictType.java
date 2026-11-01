package com.villaguard.event;

/**
 * 운영자 판정 3종 (operator_verdict.verdict, D-06). 재판정 없음 (tables.md 1.1 A3)
 */
public enum VerdictType {

	/** 오탐 확정 */
	FALSE_POSITIVE,

	/** 정탐 (신고 기각) */
	TRUE_POSITIVE,

	/** 판단 불가 */
	INCONCLUSIVE

}
