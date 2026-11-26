package com.villaguard.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDateTime;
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
 * PATCH /api/events/{event_id} 종료·confidence·등급 상향 검증 (BE-4·BE-13, contracts 1.4·3.2). 실제 MySQL까지 통과시켜 확인한다.
 * 상향 알림 작업(대상·5분 제한·동시 요청)은 {@code com.villaguard.notification.LevelUpgradeAlertTest}에서 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class WorkerEventUpdateTest extends WorkerApiDbTestSupport {

	private static final String STARTED_AT = "2027-01-01T10:00:00+09:00";

	private static final String ENDED_AT = "2027-01-01T10:00:43+09:00";

	/** zone-201-door에 이벤트를 만든다 (POST) */
	private String create(int n, String level) throws Exception {
		String id = testEventId(n);
		String action = "CAUTION".equals(level) ? "LOITERING" : "INTRUSION_ATTEMPT";
		postEvent(eventJson(id, "cam-01", "zone-201-door", level, action, STARTED_AT)).andExpect(status().isCreated());
		return id;
	}

	private ResultActions patchEvent(String eventId, String body) throws Exception {
		return this.mockMvc.perform(patch("/api/events/" + eventId).header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private Map<String, Object> row(String eventId) {
		return this.jdbc.queryForMap("""
				SELECT level, action, status, started_at, ended_at, received_at, confidence
				FROM event WHERE id = ?
				""", eventId);
	}

	private static String endedAtJson(String endedAt) {
		return "{\"ended_at\": \"" + endedAt + "\"}";
	}

	@Test
	@DisplayName("ended_at을 보내면 200, 상태 ENDED, 응답은 갱신된 이벤트(WorkerEvent)")
	void endsEvent() throws Exception {
		String id = create(1, "SUSPECT");

		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(id))
			.andExpect(jsonPath("$.camera_id").value("cam-01"))
			.andExpect(jsonPath("$.zone_id").value("zone-201-door"))
			.andExpect(jsonPath("$.level").value("SUSPECT"))
			.andExpect(jsonPath("$.action").value("INTRUSION_ATTEMPT"))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.started_at").value(STARTED_AT))
			.andExpect(jsonPath("$.ended_at").value(ENDED_AT))
			.andExpect(jsonPath("$.confidence").value(0.91))
			.andExpect(jsonPath("$.model_version").value("door-gru-0.1"));

		assertThat(row(id)).containsEntry("status", "ENDED")
			.containsEntry("ended_at", LocalDateTime.of(2027, 1, 1, 10, 0, 43));
	}

	@Test
	@DisplayName("같은 ended_at이 다시 오면 재시도로 보고 200, 값은 그대로 (contracts 1.4)")
	void sameEndedAtIsRetry() throws Exception {
		String id = create(2, "SUSPECT");
		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());

		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.ended_at").value(ENDED_AT));
		// 같은 순간을 다른 오프셋으로 보내도 같은 값
		patchEvent(id, endedAtJson("2027-01-01T01:00:43Z")).andExpect(status().isOk());

		assertThat(row(id)).containsEntry("ended_at", LocalDateTime.of(2027, 1, 1, 10, 0, 43));
	}

	@Test
	@DisplayName("종료된 이벤트에 다른 ended_at이 오면 409 EVENT_ENDED, 값은 그대로")
	void differentEndedAtOnEndedEvent() throws Exception {
		String id = create(3, "SUSPECT");
		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());

		patchEvent(id, endedAtJson("2027-01-01T10:01:30+09:00")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EVENT_ENDED"))
			.andExpect(jsonPath("$.message").value("종료된 이벤트는 등급이나 종료 시각을 바꿀 수 없습니다"));

		assertThat(row(id)).containsEntry("ended_at", LocalDateTime.of(2027, 1, 1, 10, 0, 43));
	}

	@Test
	@DisplayName("ended_at이 started_at보다 앞서면 400과 errors[ended_at], 같은 시각은 허용")
	void endedAtBeforeStartedAt() throws Exception {
		String id = create(4, "SUSPECT");

		patchEvent(id, endedAtJson("2027-01-01T09:59:59+09:00")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("ended_at"));
		assertThat(row(id)).containsEntry("status", "OPEN");

		patchEvent(id, endedAtJson(STARTED_AT)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ENDED"));
	}

	@Test
	@DisplayName("confidence만 와도 저장된 값보다 크면 갱신(소수 셋째 자리 반올림)하고, 종료된 이벤트도 같은 규칙")
	void confidenceOnly() throws Exception {
		// POST로 저장된 값은 0.910
		String id = create(5, "SUSPECT");

		patchEvent(id, "{\"confidence\": 0.9876}").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("OPEN"))
			.andExpect(jsonPath("$.confidence").value(0.988));
		assertThat((BigDecimal) row(id).get("confidence")).isEqualByComparingTo("0.988");

		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());
		patchEvent(id, "{\"confidence\": 0.995}").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ENDED"));
		assertThat((BigDecimal) row(id).get("confidence")).isEqualByComparingTo("0.995");
	}

	@Test
	@DisplayName("작은 값이나 같은 값이 나중에 오면 200이고 confidence는 그대로 (outbox 재전송으로 순서가 뒤바뀐 경우)")
	void smallerConfidenceLaterIsIgnored() throws Exception {
		String id = create(13, "SUSPECT");
		patchEvent(id, "{\"confidence\": 0.95}").andExpect(status().isOk());

		// 작은 값: 200, 응답·DB 모두 0.95 유지
		patchEvent(id, "{\"confidence\": 0.93}").andExpect(status().isOk())
			.andExpect(jsonPath("$.confidence").value(0.95));
		// 같은 값, 반올림하면 같아지는 값도 그대로
		patchEvent(id, "{\"confidence\": 0.95}").andExpect(status().isOk());
		patchEvent(id, "{\"confidence\": 0.9504}").andExpect(status().isOk());
		assertThat((BigDecimal) row(id).get("confidence")).isEqualByComparingTo("0.950");

		// 종료된 이벤트도 같은 규칙. 작은 confidence와 같은 ended_at 재시도가 함께 와도 200이고 값은 그대로
		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());
		patchEvent(id, "{\"ended_at\": \"" + ENDED_AT + "\", \"confidence\": 0.80}").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.confidence").value(0.95));
		assertThat((BigDecimal) row(id).get("confidence")).isEqualByComparingTo("0.950");
	}

	@Test
	@DisplayName("ended_at과 confidence를 함께 보내면 둘 다 반영한다 (contracts 3.2 예시)")
	void endedAtAndConfidenceTogether() throws Exception {
		String id = create(6, "SUSPECT");

		patchEvent(id, "{\"ended_at\": \"" + ENDED_AT + "\", \"confidence\": 0.95}").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.confidence").value(0.95));

		assertThat(row(id)).containsEntry("status", "ENDED");
		assertThat((BigDecimal) row(id).get("confidence")).isEqualByComparingTo("0.950");
	}

	@Test
	@DisplayName("없는 이벤트는 404 NOT_FOUND, 응답 원문에 errors 키가 아예 없음")
	void unknownEvent() throws Exception {
		String raw = patchEvent(testEventId(99), endedAtJson(ENDED_AT)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		// jsonPath doesNotExist는 "errors": null도 통과시키므로 원문으로 확인
		assertThat(raw).doesNotContain("\"errors\"");
	}

	@Test
	@DisplayName("밀리초가 붙은 ended_at은 초 단위로 잘라 저장하고, 같은 값 재시도는 200 (contracts 1.2)")
	void millisecondsTruncated() throws Exception {
		String id = create(12, "SUSPECT");

		patchEvent(id, endedAtJson("2027-01-01T10:00:43.789+09:00")).andExpect(status().isOk())
			.andExpect(jsonPath("$.ended_at").value(ENDED_AT));
		assertThat(row(id)).containsEntry("ended_at", LocalDateTime.of(2027, 1, 1, 10, 0, 43));

		// 같은 값 재시도, 밀리초 없는 같은 초도 재시도로 본다
		patchEvent(id, endedAtJson("2027-01-01T10:00:43.789+09:00")).andExpect(status().isOk());
		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());
		assertThat(row(id)).containsEntry("ended_at", LocalDateTime.of(2027, 1, 1, 10, 0, 43));
	}

	@Test
	@DisplayName("종료된 CAUTION 이벤트에 level SUSPECT가 오면 409 EVENT_ENDED, 등급은 그대로. action이 없거나 잘못돼도 409가 먼저")
	void upgradeOnEndedEvent() throws Exception {
		String id = create(7, "CAUTION");
		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());

		for (String body : List.of("{\"level\": \"SUSPECT\", \"action\": \"INTRUSION_ATTEMPT\"}",
				"{\"level\": \"SUSPECT\"}", "{\"level\": \"SUSPECT\", \"action\": \"LOITERING\"}")) {
			patchEvent(id, body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EVENT_ENDED"));
		}

		assertThat(row(id)).containsEntry("level", "CAUTION").containsEntry("action", "LOITERING");
	}

	@Test
	@DisplayName("이미 SUSPECT인 이벤트에 level SUSPECT가 오면 재시도로 보고 200, 다른 action이면 400과 errors[action]")
	void suspectAgain() throws Exception {
		String id = create(8, "SUSPECT");

		patchEvent(id, "{\"level\": \"SUSPECT\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.level").value("SUSPECT"));
		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"INTRUSION_ATTEMPT\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.action").value("INTRUSION_ATTEMPT"));
		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"DOOR_TAMPERING\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("action"));

		assertThat(row(id)).containsEntry("level", "SUSPECT").containsEntry("action", "INTRUSION_ATTEMPT");
	}

	@Test
	@DisplayName("종료된 SUSPECT 이벤트에 level SUSPECT만, 또는 같은 action과 함께 오면 재시도로 보고 200이고 아무것도 바뀌지 않는다. 다른 action이면 400")
	void suspectAgainOnEndedEvent() throws Exception {
		String id = create(14, "SUSPECT");
		patchEvent(id, endedAtJson(ENDED_AT)).andExpect(status().isOk());
		Map<String, Object> before = row(id);
		assertThat(before).containsEntry("status", "ENDED");

		// level만: 200, 응답도 저장된 값 그대로
		patchEvent(id, "{\"level\": \"SUSPECT\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.level").value("SUSPECT"))
			.andExpect(jsonPath("$.action").value("INTRUSION_ATTEMPT"))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.ended_at").value(ENDED_AT));
		// 저장된 것과 같은 action과 함께: 200 (contracts 1.4·3.2)
		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"INTRUSION_ATTEMPT\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.level").value("SUSPECT"))
			.andExpect(jsonPath("$.action").value("INTRUSION_ATTEMPT"))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.ended_at").value(ENDED_AT));
		// 다른 action: 상향 없는 action 변경이라 400 (409가 아님)
		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"DOOR_TAMPERING\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("action"));

		Map<String, Object> after = row(id);
		for (String column : List.of("level", "action", "status", "ended_at")) {
			assertThat(after.get(column)).as(column).isEqualTo(before.get(column));
		}
	}

	@Test
	@DisplayName("진행 중인 CAUTION에 level SUSPECT와 SUSPECT 기본 행동이 오면 200, 등급·행동이 바뀌고 응답도 갱신된 값")
	void upgrade() throws Exception {
		String id = create(9, "CAUTION");

		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"DOOR_TAMPERING\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.level").value("SUSPECT"))
			.andExpect(jsonPath("$.action").value("DOOR_TAMPERING"))
			.andExpect(jsonPath("$.status").value("OPEN"));

		assertThat(row(id)).containsEntry("level", "SUSPECT").containsEntry("action", "DOOR_TAMPERING")
			.containsEntry("status", "OPEN");
	}

	@Test
	@DisplayName("상향 action은 기본 등급이 SUSPECT인 행동 4개 모두 받는다 (contracts 4장)")
	void upgradeAcceptsSuspectActions() throws Exception {
		List<String> actions = List.of("INTRUSION_ATTEMPT", "DOOR_TAMPERING", "REPEATED_KNOCKING", "WALL_CLIMBING");
		for (int i = 0; i < actions.size(); i++) {
			String id = create(30 + i, "CAUTION");

			patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"" + actions.get(i) + "\"}")
				.andExpect(status().isOk());

			assertThat(row(id)).as(actions.get(i)).containsEntry("level", "SUSPECT")
				.containsEntry("action", actions.get(i));
		}
	}

	@Test
	@DisplayName("진행 중인 CAUTION에 action 없이 level만 오면 400과 errors[action], 아무것도 바뀌지 않는다")
	void upgradeWithoutAction() throws Exception {
		String id = create(16, "CAUTION");

		patchEvent(id, "{\"level\": \"SUSPECT\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("action"));

		assertThat(row(id)).containsEntry("level", "CAUTION").containsEntry("action", "LOITERING");
	}

	@Test
	@DisplayName("상향 action이 기본 등급 CAUTION인 행동(LOITERING)이면 400과 errors[action], 같이 온 ended_at·confidence도 반영하지 않는다")
	void upgradeWithCautionAction() throws Exception {
		String id = create(17, "CAUTION");

		patchEvent(id, """
				{"level": "SUSPECT", "action": "LOITERING", "ended_at": "%s", "confidence": 0.99}
				""".formatted(ENDED_AT))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("action"));

		Map<String, Object> row = row(id);
		assertThat(row).containsEntry("level", "CAUTION").containsEntry("action", "LOITERING")
			.containsEntry("status", "OPEN");
		assertThat((BigDecimal) row.get("confidence")).isEqualByComparingTo("0.910");
	}

	@Test
	@DisplayName("진행 중인 CAUTION에 상향과 ended_at·confidence가 함께 오면 모두 반영한다 (요청을 받은 때 OPEN이므로)")
	void upgradeWithEndedAtTogether() throws Exception {
		String id = create(18, "CAUTION");

		patchEvent(id, """
				{"level": "SUSPECT", "action": "INTRUSION_ATTEMPT", "ended_at": "%s", "confidence": 0.99}
				""".formatted(ENDED_AT))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.level").value("SUSPECT"))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.ended_at").value(ENDED_AT));

		Map<String, Object> row = row(id);
		assertThat(row).containsEntry("level", "SUSPECT").containsEntry("action", "INTRUSION_ATTEMPT")
			.containsEntry("status", "ENDED")
			.containsEntry("ended_at", LocalDateTime.of(2027, 1, 1, 10, 0, 43));
		assertThat((BigDecimal) row.get("confidence")).isEqualByComparingTo("0.990");
	}

	@Test
	@DisplayName("상향한 뒤 같은 상향 재시도(같은 action, 또는 level만)는 200이고 다른 action은 400")
	void upgradeRetry() throws Exception {
		String id = create(19, "CAUTION");
		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"DOOR_TAMPERING\"}").andExpect(status().isOk());

		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"DOOR_TAMPERING\"}").andExpect(status().isOk());
		patchEvent(id, "{\"level\": \"SUSPECT\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.action").value("DOOR_TAMPERING"));
		patchEvent(id, "{\"level\": \"SUSPECT\", \"action\": \"INTRUSION_ATTEMPT\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("action"));

		assertThat(row(id)).containsEntry("level", "SUSPECT").containsEntry("action", "DOOR_TAMPERING");
	}

	@Test
	@DisplayName("저장된 SUSPECT 이벤트에 하향(level CAUTION)이 오면 400과 errors[level], 같이 온 값도 반영하지 않는다")
	void downgradeRejected() throws Exception {
		String id = create(20, "SUSPECT");

		patchEvent(id, """
				{"level": "CAUTION", "action": "LOITERING", "ended_at": "%s", "confidence": 0.99}
				""".formatted(ENDED_AT))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("level"));

		Map<String, Object> row = row(id);
		assertThat(row).containsEntry("level", "SUSPECT").containsEntry("action", "INTRUSION_ATTEMPT")
			.containsEntry("status", "OPEN");
		assertThat((BigDecimal) row.get("confidence")).isEqualByComparingTo("0.910");
	}

	@Test
	@DisplayName("저장된 CAUTION 이벤트에 action만 오면 400과 errors[action], 아무것도 바뀌지 않는다 (action은 상향과 함께만)")
	void actionOnlyOnCaution() throws Exception {
		String id = create(21, "CAUTION");

		patchEvent(id, "{\"action\": \"INTRUSION_ATTEMPT\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("action"));

		assertThat(row(id)).containsEntry("level", "CAUTION").containsEntry("action", "LOITERING");
	}

	@Test
	@DisplayName("상향 없는 PATCH(종료·confidence)는 알림 작업을 만들지 않고 감지·수신 시각, 등급·행동을 바꾸지 않는다")
	void patchKeepsOtherFieldsAndNotifications() throws Exception {
		this.jdbc.update("UPDATE users SET telegram_chat_id = 920100001, telegram_linked_at = NOW() WHERE id = 3");
		String id = create(10, "SUSPECT");
		Map<String, Object> before = row(id);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", id)).isEqualTo(1);

		patchEvent(id, "{\"ended_at\": \"" + ENDED_AT + "\", \"confidence\": 0.97}").andExpect(status().isOk());

		Map<String, Object> after = row(id);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ?", id)).isEqualTo(1);
		for (String column : List.of("level", "action", "started_at", "received_at")) {
			assertThat(after.get(column)).as(column).isEqualTo(before.get(column));
		}
	}

	@Test
	@DisplayName("동시성: 같은 이벤트에 서로 다른 ended_at 2건이 동시에 오면 200 한 건, 409 한 건이고 200 쪽 값이 남는다")
	void concurrentDifferentEndedAt() throws Exception {
		String id = create(11, "SUSPECT");
		List<String> endedAts = List.of("2027-01-01T10:00:43+09:00", "2027-01-01T10:00:50+09:00");
		List<Callable<Map.Entry<Integer, String>>> tasks = endedAts.stream()
			.<Callable<Map.Entry<Integer, String>>>map((endedAt) -> () -> Map
				.entry(patchEvent(id, endedAtJson(endedAt)).andReturn().getResponse().getStatus(), endedAt))
			.toList();

		List<Map.Entry<Integer, String>> results = runConcurrently(tasks);

		assertThat(results).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(200, 409);
		String winner = results.stream().filter((r) -> r.getKey() == 200).findFirst().orElseThrow().getValue();
		LocalDateTime expected = LocalDateTime.parse(winner.substring(0, 19));
		assertThat(row(id)).containsEntry("ended_at", expected);
	}

}
