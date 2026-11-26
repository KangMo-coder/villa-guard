package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * CAUTION → SUSPECT 등급 상향 알림 (BE-13, contracts 2장·3.2·5장, D-10, tables.md 3.13).
 * PATCH /api/events/{event_id}를 실제 MySQL까지 통과시켜 알림 작업(notification) 행이 어떻게 생기는지 확인한다.
 * <ul>
 * <li>상향 알림은 POST와 같은 규칙(공용 영역 제외, 연결된 주민, 5분 제한)이고 CAUTION 알림을 받은 주민에게도 다시 보낸다</li>
 * <li>5분 제한은 같은 영역의 SUSPECT 알림 작업과 이 이벤트의 started_at으로 비교한다</li>
 * </ul>
 * 시드: 201호 = resident201(user 3) ← zone-201-door(cam-01), zone-common-entrance(cam-02)는 공용.
 * 정리는 WorkerApiDbTestSupport가 한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class LevelUpgradeAlertTest extends WorkerApiDbTestSupport {

	private static final long RESIDENT_201 = 3L;

	private static final long CHAT_201 = 920100001L;

	/** 시드 이벤트와 겹치지 않는 기준 감지 시각 */
	private static final LocalDateTime BASE = LocalDateTime.of(2027, 2, 1, 10, 0, 0);

	private static final String UPGRADE = "{\"level\": \"SUSPECT\", \"action\": \"INTRUSION_ATTEMPT\"}";

	private void linkTelegram() {
		this.jdbc.update("UPDATE users SET telegram_chat_id = ?, telegram_linked_at = NOW() WHERE id = ?", CHAT_201,
				RESIDENT_201);
	}

	private void enableCautionAlert() {
		this.jdbc.update("UPDATE users SET caution_alert_enabled = TRUE WHERE id = ?", RESIDENT_201);
	}

	/** BASE + offsetSeconds를 API 형식(+09:00, 초 단위)으로 */
	private static String at(long offsetSeconds) {
		return BASE.plusSeconds(offsetSeconds).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")) + "+09:00";
	}

	/** 이벤트를 만들고 201인지 확인한다. CAUTION은 LOITERING, SUSPECT는 INTRUSION_ATTEMPT */
	private String send(int n, String zoneId, String level, long offsetSeconds) throws Exception {
		String id = testEventId(n);
		String camera = zoneId.equals("zone-201-door") ? "cam-01" : "cam-02";
		String action = "CAUTION".equals(level) ? "LOITERING" : "INTRUSION_ATTEMPT";
		postEvent(eventJson(id, camera, zoneId, level, action, at(offsetSeconds))).andExpect(status().isCreated());
		return id;
	}

	private ResultActions patchEvent(String eventId, String body) throws Exception {
		return this.mockMvc.perform(patch("/api/events/" + eventId).header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private int notifications(String eventId, String level) {
		return count("SELECT COUNT(*) FROM notification WHERE event_id = ? AND level = ?", eventId, level);
	}

	private int suspectNotifiedEvents() {
		return count("SELECT COUNT(DISTINCT event_id) FROM notification WHERE event_id LIKE ? AND level = 'SUSPECT'",
				TEST_ID_PREFIX + "%");
	}

	@Test
	@DisplayName("완료 기준: CAUTION 알림을 받은 주민에게 상향 알림 1건이 더 생기고(level SUSPECT, dedup_key 끝 :SUSPECT), 같은 상향 재시도는 200이고 늘지 않는다")
	void upgradeNotifiesOnce() throws Exception {
		linkTelegram();
		enableCautionAlert();
		String id = send(1, "zone-201-door", "CAUTION", 0);
		assertThat(notifications(id, "CAUTION")).isEqualTo(1);

		patchEvent(id, UPGRADE).andExpect(status().isOk());

		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"SELECT level, status, recipient_user_id, chat_id, dedup_key FROM notification WHERE event_id = ? ORDER BY id",
				id);
		assertThat(rows).hasSize(2);
		assertThat(rows.get(0)).containsEntry("level", "CAUTION")
			.containsEntry("dedup_key", "RESIDENT_INTRUSION:" + id + ":" + RESIDENT_201 + ":CAUTION");
		Map<String, Object> upgraded = rows.get(1);
		assertThat(upgraded).containsEntry("level", "SUSPECT")
			.containsEntry("status", "PENDING")
			.containsEntry("dedup_key", "RESIDENT_INTRUSION:" + id + ":" + RESIDENT_201 + ":SUSPECT");
		assertThat(((Number) upgraded.get("recipient_user_id")).longValue()).isEqualTo(RESIDENT_201);
		assertThat(((Number) upgraded.get("chat_id")).longValue()).isEqualTo(CHAT_201);

		// 같은 상향 재시도: 같은 action, level만 → 200, 알림은 그대로 2건
		patchEvent(id, UPGRADE).andExpect(status().isOk());
		patchEvent(id, "{\"level\": \"SUSPECT\"}").andExpect(status().isOk());
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", id)).isEqualTo(2);
	}

	@Test
	@DisplayName("주의 알림을 끈 주민: CAUTION 때는 알림이 없고 상향하면 SUSPECT 알림 1건")
	void upgradeNotifiesResidentWithoutCautionOptIn() throws Exception {
		linkTelegram();
		String id = send(1, "zone-201-door", "CAUTION", 0);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", id)).isZero();

		patchEvent(id, UPGRADE).andExpect(status().isOk());

		assertThat(notifications(id, "SUSPECT")).isEqualTo(1);
		assertThat(notifications(id, "CAUTION")).isZero();
	}

	@Test
	@DisplayName("상향과 ended_at이 함께 와도 종료와 함께 상향 알림을 만든다")
	void upgradeWithEndedAtNotifies() throws Exception {
		linkTelegram();
		String id = send(1, "zone-201-door", "CAUTION", 0);

		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"INTRUSION_ATTEMPT\", \"ended_at\": \"" + at(40) + "\"}")
			.andExpect(status().isOk());

		assertThat(this.jdbc.queryForObject("SELECT status FROM event WHERE id = ?", String.class, id))
			.isEqualTo("ENDED");
		assertThat(notifications(id, "SUSPECT")).isEqualTo(1);
	}

	@Test
	@DisplayName("공용 영역 CAUTION을 상향하면 등급만 바뀌고 알림 작업은 없다 (D-04)")
	void commonZoneUpgradeNoNotification() throws Exception {
		linkTelegram();
		String id = send(1, "zone-common-entrance", "CAUTION", 0);

		patchEvent(id, UPGRADE).andExpect(status().isOk());

		assertThat(this.jdbc.queryForObject("SELECT level FROM event WHERE id = ?", String.class, id))
			.isEqualTo("SUSPECT");
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id LIKE ?", TEST_ID_PREFIX + "%")).isZero();
	}

	@Test
	@DisplayName("400으로 거절된 상향은 알림 작업을 만들지 않는다")
	void rejectedUpgradeNoNotification() throws Exception {
		linkTelegram();
		String id = send(1, "zone-201-door", "CAUTION", 0);

		patchEvent(id, "{\"level\": \"SUSPECT\"}").andExpect(status().isBadRequest());

		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", id)).isZero();
	}

	@Test
	@DisplayName("5분 제한: 같은 영역에서 started_at이 3분 앞선 SUSPECT 알림 이벤트가 있으면 상향 알림은 없고 등급은 바뀐다")
	void upgradeSuppressedByNearbySuspect() throws Exception {
		linkTelegram();
		String suspect = send(1, "zone-201-door", "SUSPECT", 0);
		String caution = send(2, "zone-201-door", "CAUTION", 180);

		patchEvent(caution, UPGRADE).andExpect(status().isOk());

		assertThat(notifications(suspect, "SUSPECT")).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", caution)).isZero();
		assertThat(this.jdbc.queryForObject("SELECT level FROM event WHERE id = ?", String.class, caution))
			.isEqualTo("SUSPECT");
	}

	@Test
	@DisplayName("5분 제한은 상향한 시각이 아니라 started_at 기준: 정확히 5분 앞선 SUSPECT 알림 이벤트는 제한 밖이라 상향 알림을 만든다")
	void upgradeComparesStartedAt() throws Exception {
		linkTelegram();
		send(1, "zone-201-door", "SUSPECT", 0);
		String caution = send(2, "zone-201-door", "CAUTION", 300);

		patchEvent(caution, UPGRADE).andExpect(status().isOk());

		assertThat(notifications(caution, "SUSPECT")).isEqualTo(1);
	}

	@Test
	@DisplayName("상향된 이벤트의 CAUTION 알림은 그대로 CAUTION 비교 대상: 3분 뒤 새 CAUTION 이벤트는 기록만 한다")
	void upgradedEventStillCountsForCaution() throws Exception {
		linkTelegram();
		enableCautionAlert();
		String first = send(1, "zone-201-door", "CAUTION", 0);
		patchEvent(first, UPGRADE).andExpect(status().isOk());

		String second = send(2, "zone-201-door", "CAUTION", 180);

		assertThat(notifications(first, "CAUTION")).isEqualTo(1);
		assertThat(notifications(first, "SUSPECT")).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", second)).isZero();
	}

	@Test
	@DisplayName("상향 알림도 SUSPECT 비교 대상: 3분 뒤 감지된 SUSPECT 이벤트는 기록만 한다")
	void upgradedSuspectSuppressesLaterSuspect() throws Exception {
		linkTelegram();
		String caution = send(1, "zone-201-door", "CAUTION", 0);
		patchEvent(caution, UPGRADE).andExpect(status().isOk());

		String suspect = send(2, "zone-201-door", "SUSPECT", 180);

		assertThat(notifications(caution, "SUSPECT")).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", suspect)).isZero();
	}

	@Test
	@DisplayName("동시성: 같은 이벤트에 상향 2건이 동시에 와도 둘 다 200이고 SUSPECT 알림은 1건")
	void concurrentSameUpgrade() throws Exception {
		linkTelegram();
		String id = send(1, "zone-201-door", "CAUTION", 0);
		List<Callable<Integer>> tasks = List.of(
				() -> patchEvent(id, UPGRADE).andReturn().getResponse().getStatus(),
				() -> patchEvent(id, UPGRADE).andReturn().getResponse().getStatus());

		List<Integer> statuses = runConcurrently(tasks);

		assertThat(statuses).containsOnly(200);
		assertThat(notifications(id, "SUSPECT")).isEqualTo(1);
	}

	@Test
	@DisplayName("동시성: 같은 영역에서 started_at이 1분 차이인 CAUTION 2건을 동시에 상향해도 SUSPECT 알림이 생긴 이벤트는 1개")
	void concurrentNearbyUpgrades() throws Exception {
		linkTelegram();
		String first = send(1, "zone-201-door", "CAUTION", 0);
		String second = send(2, "zone-201-door", "CAUTION", 60);
		List<Callable<Integer>> tasks = List.of(
				() -> patchEvent(first, UPGRADE).andReturn().getResponse().getStatus(),
				() -> patchEvent(second, UPGRADE).andReturn().getResponse().getStatus());

		List<Integer> statuses = runConcurrently(tasks);

		assertThat(statuses).containsOnly(200);
		assertThat(suspectNotifiedEvents()).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM event WHERE id IN (?, ?) AND level = 'SUSPECT'", first, second))
			.isEqualTo(2);
	}

	@Test
	@DisplayName("동시성: 상향 PATCH(이벤트 → 영역 잠금)와 같은 영역 SUSPECT POST(영역 잠금)가 동시에 와도 교착 없이 둘 다 성공하고 SUSPECT 알림이 생긴 이벤트는 1개 (5번 반복)")
	void concurrentUpgradeAndPost() throws Exception {
		linkTelegram();
		for (int round = 0; round < 5; round++) {
			// 회차마다 30분씩 떨어뜨려 앞 회차 알림과 5분 제한이 겹치지 않게 한다
			long base = round * 1800L;
			String caution = send(round * 2 + 1, "zone-201-door", "CAUTION", base);
			String suspectId = testEventId(round * 2 + 2);
			String suspectBody = eventJson(suspectId, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT",
					at(base + 60));
			List<Callable<Integer>> tasks = List.of(
					() -> patchEvent(caution, UPGRADE).andReturn().getResponse().getStatus(),
					() -> postEvent(suspectBody).andReturn().getResponse().getStatus());

			List<Integer> statuses = runConcurrently(tasks);

			assertThat(statuses).as("회차 %d", round).containsExactlyInAnyOrder(200, 201);
			assertThat(count("""
					SELECT COUNT(DISTINCT event_id) FROM notification
					WHERE event_id IN (?, ?) AND level = 'SUSPECT'
					""", caution, suspectId)).as("회차 %d", round).isEqualTo(1);
		}
	}

}
