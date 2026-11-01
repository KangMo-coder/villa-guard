package com.villaguard.event;

/**
 * 이벤트 등급 (event.level, D-05 2단계 등급). 주민 알림은 침입 의심(SUSPECT)만 발송 (D-10).
 */
public enum EventLevel {

	/** 주의 */
	CAUTION,

	/** 침입 의심 */
	SUSPECT

}
