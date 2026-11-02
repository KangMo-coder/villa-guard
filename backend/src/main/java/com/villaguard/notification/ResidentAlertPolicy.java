package com.villaguard.notification;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.event.Event;
import com.villaguard.event.EventLevel;
import com.villaguard.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주민 침입 알림 대상·정책 결정 (BE-4, D-04, D-05, D-10, contracts 5장, tables.md 3.13).
 * <p>
 * 이벤트 저장과 같은 트랜잭션에서 PENDING 알림 행만 만든다(Transactional Outbox). 실제 텔레그램 발송은 BE-9.
 * 트랜잭션 없이 부르면 예외가 나도록 MANDATORY로 둔다.
 * <p>
 * 동시 요청 때 5분 제한이 뚫리지 않으려면 부르는 쪽이 영역 행을 먼저 잠그고(ZoneRepository.findByIdForUpdate)
 * READ COMMITTED 트랜잭션이어야 한다 (EventIngestService).
 */
@Component
public class ResidentAlertPolicy {

	private static final Logger log = LoggerFactory.getLogger(ResidentAlertPolicy.class);

	/** 같은 영역·등급 재발송 제한 (D-10) */
	static final Duration RESEND_LIMIT = Duration.ofMinutes(5);

	private final NotificationRepository notificationRepository;

	public ResidentAlertPolicy(NotificationRepository notificationRepository) {
		this.notificationRepository = notificationRepository;
	}

	/**
	 * 이벤트의 알림 작업을 만든다. 만든 행 수를 돌려준다.
	 * <ol>
	 * <li>공용(COMMON) 영역은 만들지 않음 (운영자 화면에만 노출, D-04)</li>
	 * <li>수신자: 영역에 매핑된 세대의 텔레그램 연결 주민. CAUTION은 주의 알림을 켠 사용자만</li>
	 * <li>같은 영역·등급에서 감지 시각 앞뒤 5분 안에 알림 작업이 만들어진 이벤트가 있으면 기록만 (D-10)</li>
	 * </ol>
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public int createFor(Event event) {
		if (event.getZone().getType() == ZoneType.COMMON) {
			return 0;
		}
		List<User> recipients = this.notificationRepository.findResidentRecipients(event.getZone().getId(),
				event.getLevel() == EventLevel.CAUTION);
		if (recipients.isEmpty()) {
			return 0;
		}
		LocalDateTime startedAt = event.getStartedAt();
		if (this.notificationRepository.existsNotifiedEventBetween(event.getZone().getId(), event.getLevel(),
				startedAt.minus(RESEND_LIMIT), startedAt.plus(RESEND_LIMIT), event.getId())) {
			log.info("5분 재발송 제한으로 알림 작업을 만들지 않음 event_id={} zone_id={} level={}", event.getId(),
					event.getZone().getId(), event.getLevel());
			return 0;
		}
		this.notificationRepository
			.saveAll(recipients.stream().map((user) -> Notification.residentIntrusion(event, user)).toList());
		return recipients.size();
	}

}
