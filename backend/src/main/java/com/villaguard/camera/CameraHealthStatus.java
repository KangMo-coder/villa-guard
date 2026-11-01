package com.villaguard.camera;

/**
 * 카메라 수신 상태 (camera.health_status, contracts 3.5). 판단 규칙은 BE-9 끊김 감지(서호진).
 */
public enum CameraHealthStatus {

	NORMAL,

	/** 영상 수신 중단. down_reason이 함께 있어야 함 (ck_camera_down_reason) */
	DOWN

}
