package com.villaguard.camera;

/**
 * 카메라 중단 이유 (camera.down_reason, 아키텍처 흐름 D). DOWN일 때만 값이 있다.
 */
public enum CameraDownReason {

	/** heartbeat는 오지만 새 프레임이 멈춤 */
	VIDEO_STALLED,

	/** 워커 heartbeat 자체가 끊김 */
	WORKER_SILENT

}
