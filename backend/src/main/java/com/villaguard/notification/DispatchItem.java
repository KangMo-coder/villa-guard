package com.villaguard.notification;

import java.time.LocalDateTime;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;

/**
 * 발송 직전 확인을 마친 알림 한 건. 트랜잭션 밖에서 문구를 만들고 보내는 데 필요한 값만 담는다.
 *
 * @param id 알림 id
 * @param type 알림 유형 (문구를 고른다)
 * @param reservedUntil 예약 시각 (결과 기록 조건)
 * @param chatId 보낼 수신처. 주민 알림은 발송 직전에 다시 읽은 users.telegram_chat_id, 운영자 알림은 행의 chat_id
 * @param attemptCount 지금까지 보내 본 횟수
 * @param eventId 이벤트 id (U04·운영자 웹 링크)
 * @param level 알림 작업을 만든 때의 등급 (notification.level, 주민 알림 제목). 운영자 알림에는 쓰지 않는다
 * @param action 이벤트의 지금 행동
 * @param zoneName 영역 이름 (위치)
 * @param startedAt 감지 시각 (경과 계산 기준, D-10)
 */
public record DispatchItem(long id, NotificationType type, LocalDateTime reservedUntil, long chatId, int attemptCount,
		String eventId, EventLevel level, EventAction action, String zoneName, LocalDateTime startedAt) {

	/** chat_id는 빼고 보여 준다 (이 객체가 로그나 예외 메시지에 찍혀도 수신처가 새지 않게) */
	@Override
	public String toString() {
		return "DispatchItem[id=" + this.id + ", type=" + this.type + ", reservedUntil=" + this.reservedUntil
				+ ", chatId=(가림), attemptCount="
				+ this.attemptCount + ", eventId=" + this.eventId + ", level=" + this.level + ", action=" + this.action
				+ ", zoneName=" + this.zoneName + ", startedAt=" + this.startedAt + "]";
	}

}
