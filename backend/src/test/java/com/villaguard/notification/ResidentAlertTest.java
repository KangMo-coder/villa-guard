package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;

/**
 * 알림 대상·정책 결정 (BE-4, D-04, D-05, D-10, contracts 5장, tables.md 3.13).
 * POST /api/events를 실제 MySQL까지 통과시켜 알림 작업(notification) 행이 어떻게 생기는지 확인한다.
 * <p>
 * 시드: 201호(unit 2) = resident201(user 3) ← zone-201-door(cam-01), 202호(unit 3) = resident202(user 4) ←
 * zone-202-door·zone-202-back(cam-02), zone-common-entrance(cam-02, V1.3에서 cam-01에서 옮김)은 공용. 시드 사용자는 텔레그램 미연결이라
 * 테스트마다 연결하고, 정리는 WorkerApiDbTestSupport가 한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class ResidentAlertTest extends WorkerApiDbTestSupport {

	private static final long RESIDENT_201 = 3L;

	private static final long RESIDENT_202 = 4L;

	private static final long CHAT_201 = 920100001L;

	private static final long CHAT_202 = 920200001L;

	/** 시드 이벤트와 겹치지 않는 기준 감지 시각 */
	private static final LocalDateTime BASE = LocalDateTime.of(2027, 1, 1, 10, 0, 0);

	@Autowired
	private ResidentAlertPolicy residentAlertPolicy;

	@Autowired
	private EventRepository eventRepository;

	private void linkTelegram(long userId, long chatId) {
		this.jdbc.update("UPDATE users SET telegram_chat_id = ?, telegram_linked_at = NOW() WHERE id = ?", chatId,
				userId);
	}

	private void enableCautionAlert(long userId) {
		this.jdbc.update("UPDATE users SET caution_alert_enabled = TRUE WHERE id = ?", userId);
	}

	private static String cameraOf(String zoneId) {
		return zoneId.equals("zone-201-door") ? "cam-01" : "cam-02";
	}

	/** BASE에서 offsetSeconds만큼 떨어진 감지 시각으로 이벤트를 보내고 201인지 확인한다 */
	private void send(int n, String zoneId, String level, long offsetSeconds) throws Exception {
		String action = "CAUTION".equals(level) ? "LOITERING" : "INTRUSION_ATTEMPT";
		postEvent(eventJson(testEventId(n), cameraOf(zoneId), zoneId, level, action, at(offsetSeconds)))
			.andExpect(status().isCreated());
	}

	/** BASE + offsetSeconds를 API 형식(+09:00, 초 단위)으로 */
	private static String at(long offsetSeconds) {
		return BASE.plusSeconds(offsetSeconds).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")) + "+09:00";
	}

	private int notificationsOf(int n) {
		return count("SELECT COUNT(*) FROM notification WHERE event_id = ?", testEventId(n));
	}

	private int testNotifications() {
		return count("SELECT COUNT(*) FROM notification WHERE event_id LIKE ?", TEST_ID_PREFIX + "%");
	}

	@Test
	@DisplayName("세대 전용 SUSPECT는 그 세대 연결 사용자에게만 PENDING 알림 작업 1건을 만든다 (다른 세대는 연결돼 있어도 없음)")
	void privateSuspectNotifiesOnlyThatUnit() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		linkTelegram(RESIDENT_202, CHAT_202);

		send(1, "zone-201-door", "SUSPECT", 0);

		List<Map<String, Object>> rows = this.jdbc.queryForList("""
				SELECT type, level, recipient_user_id, chat_id, status, attempt_count, dedup_key, next_attempt_at, sent_at
				FROM notification WHERE event_id = ?
				""", testEventId(1));
		assertThat(rows).hasSize(1);
		Map<String, Object> row = rows.get(0);
		assertThat(row.get("type")).isEqualTo("RESIDENT_INTRUSION");
		assertThat(row.get("level")).isEqualTo("SUSPECT");
		assertThat(((Number) row.get("recipient_user_id")).longValue()).isEqualTo(RESIDENT_201);
		assertThat(((Number) row.get("chat_id")).longValue()).isEqualTo(CHAT_201);
		assertThat(row.get("status")).isEqualTo("PENDING");
		assertThat(((Number) row.get("attempt_count")).intValue()).isZero();
		// 끝에 알림 등급 (상향하면 같은 이벤트·사용자에 CAUTION·SUSPECT 행이 하나씩 생길 수 있음, tables.md 3.13)
		assertThat(row.get("dedup_key"))
			.isEqualTo("RESIDENT_INTRUSION:" + testEventId(1) + ":" + RESIDENT_201 + ":SUSPECT");
		assertThat(row.get("next_attempt_at")).isNotNull();
		assertThat(row.get("sent_at")).isNull();
		assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_user_id = ? AND event_id LIKE ?",
				RESIDENT_202, TEST_ID_PREFIX + "%")).isZero();
	}

	@Test
	@DisplayName("공용 영역 이벤트는 저장만 하고 알림 작업을 만들지 않는다 (D-04)")
	void commonZoneNoNotification() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		linkTelegram(RESIDENT_202, CHAT_202);

		send(1, "zone-common-entrance", "SUSPECT", 0);

		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ?", testEventId(1))).isEqualTo(1);
		assertThat(testNotifications()).isZero();
	}

	@Test
	@DisplayName("텔레그램이 연결되지 않은 세대는 이벤트만 저장하고 알림 작업은 없다")
	void notLinkedNoNotification() throws Exception {
		send(1, "zone-201-door", "SUSPECT", 0);

		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ?", testEventId(1))).isEqualTo(1);
		assertThat(testNotifications()).isZero();
	}

	@Test
	@DisplayName("CAUTION은 주의 알림을 켠 사용자만 받는다: 꺼져 있으면 0건, 켜면 1건 (D-10)")
	void cautionNeedsOptIn() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		send(1, "zone-201-door", "CAUTION", 0);
		assertThat(notificationsOf(1)).isZero();

		enableCautionAlert(RESIDENT_201);
		// 앞 이벤트는 알림 작업이 없어서 5분 제한 비교 대상이 아님
		send(2, "zone-201-door", "CAUTION", 60);
		assertThat(notificationsOf(2)).isEqualTo(1);
		assertThat(this.jdbc.queryForMap("SELECT level, dedup_key FROM notification WHERE event_id = ?",
				testEventId(2)))
			.containsEntry("level", "CAUTION")
			.containsEntry("dedup_key", "RESIDENT_INTRUSION:" + testEventId(2) + ":" + RESIDENT_201 + ":CAUTION");
	}

	@Test
	@DisplayName("5분 제한: 같은 영역·등급에서 3분 뒤 감지된 이벤트는 기록만 한다")
	void suppressedWithinFiveMinutesAfter() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);

		send(1, "zone-201-door", "SUSPECT", 0);
		send(2, "zone-201-door", "SUSPECT", 180);

		assertThat(notificationsOf(1)).isEqualTo(1);
		assertThat(notificationsOf(2)).isZero();
		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ?", testEventId(2))).isEqualTo(1);
	}

	@Test
	@DisplayName("5분 제한: 늦게 도착했지만 감지 시각이 3분 앞선 이벤트도 기록만 한다 (수신 시각이 아니라 감지 시각 기준)")
	void suppressedLateArrivalBefore() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);

		send(1, "zone-201-door", "SUSPECT", 0);
		send(2, "zone-201-door", "SUSPECT", -180);

		assertThat(notificationsOf(1)).isEqualTo(1);
		assertThat(notificationsOf(2)).isZero();
	}

	@Test
	@DisplayName("5분 경계: 정확히 5분 앞·뒤는 제한 밖이라 발송하고, 4분 59초는 기록만 한다")
	void fiveMinuteBoundary() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);

		send(1, "zone-201-door", "SUSPECT", 0);
		send(2, "zone-201-door", "SUSPECT", 299);
		send(3, "zone-201-door", "SUSPECT", -299);
		send(4, "zone-201-door", "SUSPECT", 300);

		assertThat(notificationsOf(2)).isZero();
		assertThat(notificationsOf(3)).isZero();
		assertThat(notificationsOf(4)).isEqualTo(1);
	}

	@Test
	@DisplayName("5분 경계: 정확히 5분 앞선 지연 도착 이벤트도 발송한다")
	void fiveMinuteBoundaryBefore() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);

		send(1, "zone-201-door", "SUSPECT", 0);
		send(2, "zone-201-door", "SUSPECT", -300);

		assertThat(notificationsOf(2)).isEqualTo(1);
	}

	@Test
	@DisplayName("0분·3분·6분이 이어지면 0분과 6분에 알림: 바로 앞 이벤트가 아니라 알림이 생긴 이벤트와 비교한다")
	void comparesWithNotifiedEventNotPrevious() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);

		send(1, "zone-201-door", "SUSPECT", 0);
		send(2, "zone-201-door", "SUSPECT", 180);
		send(3, "zone-201-door", "SUSPECT", 360);

		assertThat(notificationsOf(1)).isEqualTo(1);
		assertThat(notificationsOf(2)).isZero();
		assertThat(notificationsOf(3)).isEqualTo(1);
	}

	@Test
	@DisplayName("다른 등급이나 다른 영역(같은 세대)은 5분 제한에 걸리지 않는다")
	void differentLevelOrZoneNotSuppressed() throws Exception {
		linkTelegram(RESIDENT_202, CHAT_202);
		enableCautionAlert(RESIDENT_202);

		send(1, "zone-202-door", "CAUTION", 0);
		send(2, "zone-202-door", "SUSPECT", 60);
		send(3, "zone-202-back", "SUSPECT", 120);

		assertThat(notificationsOf(1)).isEqualTo(1);
		assertThat(notificationsOf(2)).isEqualTo(1);
		assertThat(notificationsOf(3)).isEqualTo(1);
	}

	@Test
	@DisplayName("5분 제한의 등급은 알림 작업을 만든 때의 등급: CAUTION 알림 뒤 SUSPECT로 바뀐 이벤트는 CAUTION 비교 대상에 남고 SUSPECT 비교 대상은 아니다")
	void comparesNotificationLevelNotCurrentEventLevel() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		enableCautionAlert(RESIDENT_201);
		send(1, "zone-201-door", "CAUTION", 0);
		assertThat(notificationsOf(1)).isEqualTo(1);
		// 상향된 이벤트와 같은 상태로 만든다 (이벤트는 SUSPECT, 알림 행은 만든 때의 CAUTION 그대로)
		this.jdbc.update("UPDATE event SET level = 'SUSPECT', action = 'INTRUSION_ATTEMPT' WHERE id = ?",
				testEventId(1));

		send(2, "zone-201-door", "CAUTION", 180);
		send(3, "zone-201-door", "SUSPECT", 120);

		assertThat(notificationsOf(2)).as("CAUTION 알림이 있는 이벤트와 3분 차이").isZero();
		assertThat(notificationsOf(3)).as("이벤트 1에는 SUSPECT 알림이 없음").isEqualTo(1);
	}

	@Test
	@DisplayName("level이 없는 알림 행(이전 버전 앱이 만든 행)은 이벤트 등급으로 5분 제한을 비교한다: SUSPECT 이벤트면 3분 뒤 SUSPECT는 기록만 하고 CAUTION은 발송")
	void nullNotificationLevelComparesEventLevel() throws Exception {
		send(1, "zone-201-door", "SUSPECT", 0);
		linkTelegram(RESIDENT_201, CHAT_201);
		enableCautionAlert(RESIDENT_201);
		// V2를 모르는 이전 버전 앱이 만든 행과 같게 level 없이, dedup_key도 등급 접미사 없이 넣는다
		this.jdbc.update("""
				INSERT INTO notification (type, level, event_id, recipient_user_id, chat_id, dedup_key)
				VALUES ('RESIDENT_INTRUSION', NULL, ?, ?, ?, ?)""", testEventId(1), RESIDENT_201, CHAT_201,
				"RESIDENT_INTRUSION:" + testEventId(1) + ":" + RESIDENT_201);

		send(2, "zone-201-door", "SUSPECT", 180);
		send(3, "zone-201-door", "CAUTION", 120);

		assertThat(notificationsOf(2)).as("이벤트 1(SUSPECT)의 level 없는 알림 행과 3분 차이").isZero();
		assertThat(notificationsOf(3)).as("이벤트 1은 SUSPECT라 CAUTION 비교 대상이 아님").isEqualTo(1);
	}

	@Test
	@DisplayName("알림 작업 없이 저장만 된 이벤트(미연결 때 감지)는 5분 제한의 비교 대상이 아니다")
	void eventWithoutNotificationIsNotCompared() throws Exception {
		send(1, "zone-201-door", "SUSPECT", 0);
		linkTelegram(RESIDENT_201, CHAT_201);
		send(2, "zone-201-door", "SUSPECT", 120);

		assertThat(notificationsOf(1)).isZero();
		assertThat(notificationsOf(2)).isEqualTo(1);
	}

	@Test
	@DisplayName("같은 event_id를 다시 보내면 200이고 알림 작업은 1건 그대로다 (contracts 1.4)")
	void resendDoesNotNotifyAgain() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		String body = eventJson(testEventId(1), "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", at(0));

		postEvent(body).andExpect(status().isCreated());
		postEvent(body).andExpect(status().isOk());
		postEvent(body).andExpect(status().isOk());

		assertThat(notificationsOf(1)).isEqualTo(1);
	}

	@Test
	@DisplayName("chat_id는 알림 작업을 만든 시점의 값을 복사한다: 나중에 사용자 값이 바뀌어도 행은 그대로")
	void chatIdIsCopiedAtCreation() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		send(1, "zone-201-door", "SUSPECT", 0);

		linkTelegram(RESIDENT_201, 999999999L);

		Long chatId = this.jdbc.queryForObject("SELECT chat_id FROM notification WHERE event_id = ?", Long.class,
				testEventId(1));
		assertThat(chatId).isEqualTo(CHAT_201);
	}

	@Test
	@DisplayName("동시성: 같은 영역·등급에서 감지 시각이 가까운 다른 이벤트 10건이 동시에 와도 알림 작업이 생긴 이벤트는 1개")
	void concurrentNearbyEventsNotifyOnce() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		List<Callable<Integer>> tasks = IntStream.rangeClosed(1, 10)
			.<Callable<Integer>>mapToObj((i) -> () -> postEvent(
					eventJson(testEventId(i), "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", at(i)))
				.andReturn()
				.getResponse()
				.getStatus())
			.toList();

		List<Integer> statuses = runConcurrently(tasks);

		assertThat(statuses).containsOnly(201);
		assertThat(count("SELECT COUNT(*) FROM event WHERE id LIKE ?", TEST_ID_PREFIX + "%")).isEqualTo(10);
		assertThat(count("SELECT COUNT(DISTINCT event_id) FROM notification WHERE event_id LIKE ?",
				TEST_ID_PREFIX + "%")).isEqualTo(1);
		assertThat(testNotifications()).isEqualTo(1);
	}

	@Test
	@DisplayName("알림 작업은 이벤트 저장 트랜잭션 안에서만 만든다: 트랜잭션 없이 부르면 예외 (MANDATORY)")
	void requiresExistingTransaction() {
		Event seedEvent = this.eventRepository.findById("e0000000-0000-4000-8000-000000000001").orElseThrow();
		// 시드나 다른 테스트에 알림 행이 있어도 깨지지 않게 0이 아니라 호출 전후 개수로 비교
		int before = count("SELECT COUNT(*) FROM notification");

		assertThatThrownBy(() -> this.residentAlertPolicy.createFor(seedEvent))
			.isInstanceOf(IllegalTransactionStateException.class);
		assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(before);
	}

}
