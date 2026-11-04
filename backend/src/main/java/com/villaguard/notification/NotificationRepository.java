package com.villaguard.notification;

import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.event.EventLevel;
import com.villaguard.user.User;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 알림 작업 저장소 (tables.md 3.13). 알림 대상 결정(BE-4)에 쓰는 조회를 함께 둔다.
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
	 * 5분 재발송 제한 (D-10, tables.md 3.13): 같은 영역·같은 등급에서 감지 시각이 (from, to) 안에 있고
	 * 주민 알림 작업이 만들어진 이벤트가 있는지. 알림 상태(대기·성공·실패)는 따지지 않는다.
	 * 경계는 제외(정확히 5분 차이는 제한 밖). 자기 자신은 뺀다.
	 * 인덱스: event idx_event_zone_level_started → notification idx_notification_event
	 */
	@Query("""
			select count(e) > 0 from Event e
			where e.zone.id = :zoneId
			  and e.level = :level
			  and e.startedAt > :from
			  and e.startedAt < :to
			  and e.id <> :excludeEventId
			  and exists (select 1 from Notification n
			              where n.event = e and n.type = com.villaguard.notification.NotificationType.RESIDENT_INTRUSION)
			""")
	boolean existsNotifiedEventBetween(@Param("zoneId") String zoneId, @Param("level") EventLevel level,
			@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
			@Param("excludeEventId") String excludeEventId);

}
