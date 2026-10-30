package com.villaguard.event;

/**
 * 클립 상태 (openapi ClipStatus, contracts 3.3, D-11). DB 컬럼이 아니라 event의 clip_key·clip_deleted_at으로 계산한다.
 */
public enum ClipStatus {

	/** 업로드 전 (clip_key 없음) */
	PREPARING,

	/** 재생 가능 */
	READY,

	/** 30일 보관 후 삭제됨 (clip_deleted_at 있음) */
	EXPIRED

}
