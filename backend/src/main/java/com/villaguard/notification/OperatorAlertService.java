package com.villaguard.notification;

import com.villaguard.config.TelegramProperties;
import com.villaguard.event.Event;
import com.villaguard.event.ResponseType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주민 '실제 의심' 응답의 운영자 텔레그램 알림 작업 (BE-16, D-06, D-10, tables.md 3.13 OPERATOR_SUSPICIOUS).
 * <p>
 * 응답 저장과 같은 트랜잭션에서 PENDING 알림 행만 만든다(Transactional Outbox). 발송은 주민 알림과 같은 발송 작업자가 한다.
 * 트랜잭션 없이 부르면 예외가 나도록 MANDATORY로 둔다.
 * <ul>
 * <li>SUSPICIOUS 응답일 때만. 처음이든 다른 응답에서 바꿨든 같다</li>
 * <li>이벤트당 1회: 같은 이벤트에 운영자 알림 행이 있으면 만들지 않는다. SUSPICIOUS → UNSURE → SUSPICIOUS도, 다른 세대의 응답도 1회</li>
 * <li>운영자 수신처 설정(TELEGRAM_OPERATOR_CHAT_ID)이 비어 있으면 만들지 않는다. 응답 저장에는 영향이 없다</li>
 * <li>5분 재발송 제한(D-10)은 주민 알림 규칙이라 적용하지 않는다</li>
 * </ul>
 * 동시에 응답이 들어와도 1행이 되려면 부르는 쪽이 이벤트 행을 먼저 잠가야 한다(EventResponseService가 첫 조회로 잠금).
 * 잠금을 기다린 요청은 앞 요청이 커밋한 알림 행을 보고 만들지 않는다. 그래서 유니크 위반 예외를 잡지 않고
 * 있는지 먼저 확인한다(tables.md 3.13: 키가 겹쳐도 응답 저장이 롤백되지 않게, INSERT IGNORE는 쓰지 않음).
 */
@Service
public class OperatorAlertService {

	private static final Logger log = LoggerFactory.getLogger(OperatorAlertService.class);

	private final NotificationRepository notificationRepository;

	/** 운영자 수신처. 설정은 재시작해야 바뀌므로 만들 때 한 번 읽는다. 없으면 null */
	private final Long operatorChatId;

	public OperatorAlertService(NotificationRepository notificationRepository, TelegramProperties properties) {
		this.notificationRepository = notificationRepository;
		this.operatorChatId = properties.operatorChatId();
	}

	/**
	 * 응답을 저장한 뒤 부른다. 운영자 알림 작업을 만들었으면 true.
	 *
	 * @param event 응답한 이벤트 (호출하는 쪽이 행을 잠근 상태)
	 * @param response 방금 저장한 응답
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean onResponseSaved(Event event, ResponseType response) {
		if (response != ResponseType.SUSPICIOUS || this.operatorChatId == null) {
			return false;
		}
		if (this.notificationRepository.existsByDedupKey(Notification.operatorSuspiciousKey(event.getId()))) {
			return false;
		}
		this.notificationRepository.saveAndFlush(Notification.operatorSuspicious(event, this.operatorChatId));
		// chat_id는 남기지 않는다
		log.info("운영자 실제 의심 응답 알림 작업 생성 event={}", event.getId());
		return true;
	}

}
