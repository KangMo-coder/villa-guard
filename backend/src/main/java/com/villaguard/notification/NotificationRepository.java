package com.villaguard.notification;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.villaguard.event.EventLevel;
import com.villaguard.user.User;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 알림 작업 저장소 (tables.md 3.13). 알림 대상 결정(BE-4)과 발송 작업자(BE-9)에 쓰는 쿼리를 함께 둔다.
 */
public interface NotificationRepository extends JpaRepository<Notification, Long> {

	/**
	 * 영역 알림 수신자: 그 영역에 매핑된 세대(zone_unit)의 주민 중 텔레그램이 연결된 사용자 (D-04, D-05).
	 * cautionOnly가 true(CAUTION 이벤트)면 주의 알림을 켠 사용자만 (D-10, U07).
	 * 공용 영역은 매핑이 없어 결과가 비지만, 호출하는 쪽에서 영역 유형을 먼저 확인한다.
	 */
	@Query("""
			select u from User u
			where u.role = com.villaguard.user.Role.RESIDENT
			  and u.telegramChatId is not null
			  and u.unit.id in (select zu.unit.id from ZoneUnit zu where zu.zone.id = :zoneId)
			  and (:cautionOnly = false or u.cautionAlertEnabled = true)
			order by u.id
			""")
	List<User> findResidentRecipients(@Param("zoneId") String zoneId, @Param("cautionOnly") boolean cautionOnly);

	/**
	 * 5분 재발송 제한 (D-10, tables.md 3.13): 같은 영역에서 감지 시각이 (from, to) 안에 있고
	 * 이 등급의 주민 알림 작업이 만들어진 이벤트가 있는지. 알림 상태(대기·성공·실패)는 따지지 않는다.
	 * 경계는 제외(정확히 5분 차이는 제한 밖). 자기 자신은 뺀다.
	 * <p>
	 * 등급은 이벤트의 지금 등급이 아니라 알림 작업을 만든 때의 등급(notification.level)으로 비교한다.
	 * CAUTION 알림 뒤 SUSPECT로 상향된 이벤트도 CAUTION 비교 대상에 남아야 하기 때문이다.
	 * level이 NULL인 주민 알림 행은 V3의 CHECK(ck_notification_level)를 수동으로 풀었을 때만 생길 수 있다.
	 * 그때를 위한 안전장치로 이벤트 등급으로 비교한다.
	 * 알림 제목(NotificationSendService.levelOf)과 같은 규칙이다.
	 * 인덱스: event idx_event_zone_started → notification idx_notification_event
	 */
	@Query("""
			select count(e) > 0 from Event e
			where e.zone.id = :zoneId
			  and e.startedAt > :from
			  and e.startedAt < :to
			  and e.id <> :excludeEventId
			  and exists (select 1 from Notification n
			              where n.event = e and n.type = com.villaguard.notification.NotificationType.RESIDENT_INTRUSION
			                and (n.level = :level or (n.level is null and e.level = :level)))
			""")
	boolean existsNotifiedEventBetween(@Param("zoneId") String zoneId, @Param("level") EventLevel level,
			@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
			@Param("excludeEventId") String excludeEventId);

	/** 같은 키의 알림 작업이 이미 있는지 (운영자 실제 의심 응답 알림 이벤트당 1회, BE-16). 인덱스: uk_notification_dedup */
	boolean existsByDedupKey(String dedupKey);

	// ---- 발송 작업자 (BE-9). 결과 기록은 모두 "PENDING이고 예약 시각이 그대로인 행"만 바꾼다.
	// 예약이 풀려 다른 작업자가 다시 잡은 행이면 0행이 되어 상대 결과를 덮어쓰지 않는다.

	/**
	 * 보낼 시각이 된 알림을 잠그고 가져온다. 다른 작업자가 잠근 행은 건너뛴다(SKIP LOCKED).
	 * 주민 침입 알림과 실제 의심 응답 운영자 알림(BE-16)만 가져간다. 카메라 중단·복구 알림은 아직 보내지 않는다.
	 * 인덱스: idx_notification_pending (status, next_attempt_at)
	 */
	@Query(value = """
			SELECT id FROM notification
			WHERE status = 'PENDING' AND type IN ('RESIDENT_INTRUSION', 'OPERATOR_SUSPICIOUS') AND next_attempt_at <= :now
			ORDER BY next_attempt_at, id
			LIMIT :limit
			FOR UPDATE SKIP LOCKED""", nativeQuery = true)
	List<Long> lockDueIds(@Param("now") LocalDateTime now, @Param("limit") int limit);

	/** 예약: next_attempt_at을 예약 시각으로 미뤄 그동안 다른 작업자가 집지 않게 한다 */
	@Modifying
	@Query("update Notification n set n.nextAttemptAt = :reservedUntil where n.id in :ids")
	int reserve(@Param("ids") Collection<Long> ids, @Param("reservedUntil") LocalDateTime reservedUntil);

	/**
	 * 예약한 알림과 이벤트·영역·수신자 (발송 직전 확인용). 주민 알림은 수신자의 telegram_chat_id를 지금 값으로 읽는다.
	 * 운영자 알림은 수신자가 없으므로(ck_notification_target) 수신자는 left join
	 */
	@Query("""
			select n from Notification n
			join fetch n.event e join fetch e.zone left join fetch n.recipient
			where n.id = :id and n.status = com.villaguard.notification.NotificationStatus.PENDING
			  and n.nextAttemptAt = :reservedUntil
			""")
	Optional<Notification> findReserved(@Param("id") Long id, @Param("reservedUntil") LocalDateTime reservedUntil);

	/** 수신처가 바뀌었으면 실제로 보낼 값으로 바꾼다 (tables.md 3.13 chat_id = 실제로 보낸 수신처) */
	@Modifying
	@Query("""
			update Notification n set n.chatId = :chatId
			where n.id = :id and n.status = com.villaguard.notification.NotificationStatus.PENDING
			  and n.nextAttemptAt = :reservedUntil
			""")
	int redirect(@Param("id") Long id, @Param("reservedUntil") LocalDateTime reservedUntil,
			@Param("chatId") Long chatId);

	@Modifying
	@Query("""
			update Notification n
			set n.status = com.villaguard.notification.NotificationStatus.SENT, n.sentAt = :sentAt,
			    n.attemptCount = n.attemptCount + 1
			where n.id = :id and n.status = com.villaguard.notification.NotificationStatus.PENDING
			  and n.nextAttemptAt = :reservedUntil
			""")
	int markSent(@Param("id") Long id, @Param("reservedUntil") LocalDateTime reservedUntil,
			@Param("sentAt") LocalDateTime sentAt);

	@Modifying
	@Query("""
			update Notification n
			set n.status = com.villaguard.notification.NotificationStatus.FAILED,
			    n.attemptCount = n.attemptCount + :increment, n.lastError = :error
			where n.id = :id and n.status = com.villaguard.notification.NotificationStatus.PENDING
			  and n.nextAttemptAt = :reservedUntil
			""")
	int markFailed(@Param("id") Long id, @Param("reservedUntil") LocalDateTime reservedUntil,
			@Param("increment") int increment, @Param("error") String error);

	/** PENDING 그대로 다음 시도 시각을 정한다 (재시도·설정 문제·429) */
	@Modifying
	@Query("""
			update Notification n
			set n.nextAttemptAt = :nextAttemptAt, n.attemptCount = n.attemptCount + :increment, n.lastError = :error
			where n.id = :id and n.status = com.villaguard.notification.NotificationStatus.PENDING
			  and n.nextAttemptAt = :reservedUntil
			""")
	int retryAt(@Param("id") Long id, @Param("reservedUntil") LocalDateTime reservedUntil,
			@Param("nextAttemptAt") LocalDateTime nextAttemptAt, @Param("increment") int increment,
			@Param("error") String error);

	/** 작업자가 쉬게 되어 이번 묶음에서 보내지 못한 행을 쉬는 시간 뒤로 미룬다 (횟수는 그대로) */
	@Modifying
	@Query("""
			update Notification n set n.nextAttemptAt = :nextAttemptAt
			where n.id in :ids and n.status = com.villaguard.notification.NotificationStatus.PENDING
			  and n.nextAttemptAt = :reservedUntil
			""")
	int deferAll(@Param("ids") Collection<Long> ids, @Param("reservedUntil") LocalDateTime reservedUntil,
			@Param("nextAttemptAt") LocalDateTime nextAttemptAt);

}
