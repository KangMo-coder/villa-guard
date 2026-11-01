package com.villaguard.event;

/**
 * 이벤트 진행 상태 (event.status, contracts 3.2). ENDED ⇔ ended_at 있음 (ck_event_status_ended)
 */
public enum EventStatus {

	/** 감지 중. POST로 생성된 직후 */
	OPEN,

	/** PATCH로 ended_at이 설정됨 */
	ENDED

}
