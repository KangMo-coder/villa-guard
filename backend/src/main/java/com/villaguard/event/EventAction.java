package com.villaguard.event;

/**
 * 감지 행동 (event.action, contracts 4장 5종).
 * Must 단계에서 워커는 INTRUSION_ATTEMPT만 보내지만 백엔드·프론트는 5종을 모두 받는다 (D-05).
 */
public enum EventAction {

	INTRUSION_ATTEMPT,

	DOOR_TAMPERING,

	REPEATED_KNOCKING,

	LOITERING,

	WALL_CLIMBING

}
