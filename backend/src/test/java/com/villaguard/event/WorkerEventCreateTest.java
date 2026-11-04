package com.villaguard.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import com.villaguard.common.time.KstTime;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * POST /api/events 저장·검증·멱등 (BE-4, contracts 1.4·3.1). 실제 MySQL까지 통과시켜 확인한다.
 * 알림 대상 결정은 ResidentAlertTest에서 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class WorkerEventCreateTest extends WorkerApiDbTestSupport {

	/** 시드 이벤트(적용 시점 기준 최근·40일 전)와 겹치지 않는 고정 시각 */
	private static final String STARTED_AT = "2027-01-01T10:00:00+09:00";

	private Map<String, Object> eventRow(String eventId) {
		return this.jdbc.queryForMap("""
				SELECT camera_id, zone_id, level, action, status, started_at, ended_at, received_at,
				       confidence, model_version, debug->>'$.track_id' AS track_id, clip_key
				FROM event WHERE id = ?
				""", eventId);
	}

	@Test
	@DisplayName("세대 전용 SUSPECT 이벤트를 저장하고 201 {event_id, status: OPEN}을 돌려준다")
	void createsEvent() throws Exception {
		String id = testEventId(1);

		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.event_id").value(id))
			.andExpect(jsonPath("$.status").value("OPEN"));

		Map<String, Object> row = eventRow(id);
		assertThat(row.get("camera_id")).isEqualTo("cam-01");
		assertThat(row.get("zone_id")).isEqualTo("zone-201-door");
		assertThat(row.get("status")).isEqualTo("OPEN");
		assertThat(row.get("ended_at")).isNull();
		assertThat(row.get("clip_key")).isNull();
		assertThat((BigDecimal) row.get("confidence")).isEqualByComparingTo("0.910");
		assertThat(row.get("model_version")).isEqualTo("door-gru-0.1");
		assertThat(row.get("track_id")).isEqualTo("3");
		assertThat((LocalDateTime) row.get("started_at")).isEqualTo(LocalDateTime.of(2027, 1, 1, 10, 0, 0));
	}

	@Test
	@DisplayName("AI가 정한 level·action을 바꾸지 않고 그대로 저장한다 (contracts 5장)")
	void keepsLevelAndAction() throws Exception {
		postEvent(eventJson(testEventId(2), "cam-01", "zone-201-door", "CAUTION", "LOITERING", STARTED_AT))
			.andExpect(status().isCreated());
		postEvent(eventJson(testEventId(3), "cam-02", "zone-202-back", "SUSPECT", "DOOR_TAMPERING", STARTED_AT))
			.andExpect(status().isCreated());

		assertThat(eventRow(testEventId(2))).containsEntry("level", "CAUTION").containsEntry("action", "LOITERING");
		assertThat(eventRow(testEventId(3))).containsEntry("level", "SUSPECT")
			.containsEntry("action", "DOOR_TAMPERING");
	}

	@Test
	@DisplayName("다른 오프셋(Z)으로 온 감지 시각은 같은 순간의 한국 시간으로 저장하고, 수신 시각은 DB가 채운다")
	void timeConversionAndReceivedAt() throws Exception {
		String id = testEventId(4);
		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", "2027-01-01T01:00:00Z"))
			.andExpect(status().isCreated());

		Map<String, Object> row = eventRow(id);
		assertThat((LocalDateTime) row.get("started_at")).isEqualTo(LocalDateTime.of(2027, 1, 1, 10, 0, 0));
		assertThat((LocalDateTime) row.get("received_at")).isCloseTo(KstTime.now(),
				org.assertj.core.api.Assertions.within(1, ChronoUnit.MINUTES));
	}

	@Test
	@DisplayName("debug가 없어도 저장하고 값은 null, confidence는 소수 셋째 자리로 반올림해 저장한다")
	void noDebugAndConfidenceRounding() throws Exception {
		String id = testEventId(5);
		String body = eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT)
			.replace("\"confidence\": 0.91", "\"confidence\": 0.9126")
			.replace(",\n  \"debug\": { \"track_id\": 3, \"fine_code\": null }", "");
		assertThat(body).doesNotContain("debug").contains("0.9126");

		postEvent(body).andExpect(status().isCreated());

		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ? AND debug IS NULL", id)).isEqualTo(1);
		assertThat((BigDecimal) eventRow(id).get("confidence")).isEqualByComparingTo("0.913");
	}

	@Test
	@DisplayName("없는 카메라·영역은 404 NOT_FOUND, 저장하지 않는다")
	void unknownCameraOrZone() throws Exception {
		postEvent(eventJson(testEventId(6), "cam-99", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		postEvent(eventJson(testEventId(7), "cam-01", "zone-nowhere", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));

		assertThat(count("SELECT COUNT(*) FROM event WHERE id LIKE ?", TEST_ID_PREFIX + "%")).isZero();
	}

	@Test
	@DisplayName("영역이 카메라 소속이 아니면 400 ZONE_CAMERA_MISMATCH (contracts 1.3 문구), 저장하지 않는다")
	void zoneCameraMismatch() throws Exception {
		postEvent(eventJson(testEventId(8), "cam-02", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ZONE_CAMERA_MISMATCH"))
			.andExpect(jsonPath("$.message").value("zone-201-door는 cam-02의 영역이 아닙니다"));

		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ?", testEventId(8))).isZero();
	}

	@Test
	@DisplayName("같은 event_id를 다시 보내면 200과 현재 상태, 다른 내용이 와도 덮어쓰지 않는다 (contracts 1.4)")
	void resendIsIdempotent() throws Exception {
		String id = testEventId(9);
		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isCreated());

		postEvent(eventJson(id, "cam-01", "zone-201-door", "CAUTION", "LOITERING", "2027-01-01T11:00:00+09:00"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(id))
			.andExpect(jsonPath("$.status").value("OPEN"));

		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ?", id)).isEqualTo(1);
		assertThat(eventRow(id)).containsEntry("level", "SUSPECT").containsEntry("action", "INTRUSION_ATTEMPT");
		assertThat((LocalDateTime) eventRow(id).get("started_at")).isEqualTo(LocalDateTime.of(2027, 1, 1, 10, 0, 0));
	}

	@Test
	@DisplayName("종료된 이벤트의 event_id가 다시 오면 200 status ENDED (시드 이벤트 01)")
	void resendEndedEvent() throws Exception {
		String seedId = "e0000000-0000-4000-8000-000000000001";
		postEvent(eventJson(seedId, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(seedId))
			.andExpect(jsonPath("$.status").value("ENDED"));
	}

	@Test
	@DisplayName("같은 event_id가 동시에 10번 들어와도 저장은 1번: 201 한 번, 나머지는 200")
	void concurrentSameEventId() throws Exception {
		String id = testEventId(10);
		String body = eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT);
		List<Callable<Integer>> tasks = IntStream.range(0, 10)
			.<Callable<Integer>>mapToObj(i -> () -> postEvent(body).andReturn().getResponse().getStatus())
			.toList();

		List<Integer> statuses = runConcurrently(tasks);

		assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
		assertThat(statuses).filteredOn(s -> s == 200).hasSize(9);
		assertThat(count("SELECT COUNT(*) FROM event WHERE id = ?", id)).isEqualTo(1);
	}

}
