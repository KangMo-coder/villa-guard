package com.villaguard.notification;

/**
 * 알림 유형 (notification.type, contracts 5장, D-10). 유형별로 필요한 대상은 ck_notification_target이 막는다.
 */
public enum NotificationType {

	/** 주민 침입 의심 알림. event_id·recipient_user_id 필수 */
	RESIDENT_INTRUSION,

	/** [Should] 주민이 '실제 의심'으로 응답했을 때 운영자 알림, 이벤트당 1회 (D-06) */
	OPERATOR_SUSPICIOUS,

	/** [Should] 카메라 중단 운영자 알림. camera_id 필수 */
	OPERATOR_CAMERA_DOWN,

	/** [Should] 카메라 복구 운영자 알림 */
	OPERATOR_CAMERA_RECOVERED

}
