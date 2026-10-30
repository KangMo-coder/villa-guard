package com.villaguard.notification;

/**
 * 알림 발송 상태 (notification.status). SENT ⇔ sent_at 있음 (ck_notification_sent). 상태 전이는 BE-9(서호진)
 */
public enum NotificationStatus {

	/** 발송 대기 (재시도 대기 포함) */
	PENDING,

	/** 텔레그램 접수 성공 */
	SENT,

	/** 재시도 끝에 실패 */
	FAILED

}
