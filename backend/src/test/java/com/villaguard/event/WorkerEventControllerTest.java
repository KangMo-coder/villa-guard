package com.villaguard.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;

import com.villaguard.event.EventIngestService.CreateResult;
import com.villaguard.event.dto.WorkerEventAck;
import com.villaguard.event.dto.WorkerEventCreateRequest;
import com.villaguard.event.dto.WorkerEventResponse;
import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * POST /api/events·PATCH /api/events/{event_id} 웹 계층 (contracts 3.1·3.2, openapi WorkerEventCreate·Update).
 * 서비스는 목. 입력 검증(400 INVALID_REQUEST)과 201·200 구분, PK 중복 뒤 재조회, 401을 확인한다.
 * 실제 저장·멱등·영역 검사·종료 규칙은 WorkerEventCreateTest·WorkerEventUpdateTest(DB)에서 확인한다.
 */
class WorkerEventControllerTest extends WebSecurityTestSupport {

	private static final String WORKER_KEY = "test-only-worker-key-0123456789abcdefghij";

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	/** contracts 3.1 예시 그대로 */
	private static final String VALID_BODY = """
			{
			  "event_id": "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10",
			  "camera_id": "cam-01",
			  "zone_id": "zone-201-door",
			  "level": "SUSPECT",
			  "action": "INTRUSION_ATTEMPT",
			  "started_at": "2026-11-02T22:14:05+09:00",
			  "confidence": 0.91,
			  "model_version": "door-gru-0.1",
			  "debug": { "track_id": 3, "fine_code": null }
			}
			""";

	private ResultActions postEvent(String body) throws Exception {
		return this.mockMvc.perform(post("/api/events").header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	/** VALID_BODY에서 한 줄만 바꾼 본문 */
	private static String bodyWith(String from, String to) {
		String body = VALID_BODY.replace(from, to);
		assertThat(body).isNotEqualTo(VALID_BODY);
		return body;
	}

	@Test
	@DisplayName("새 이벤트면 201과 {event_id, status}")
	void created() throws Exception {
		given(this.eventIngestService.create(any()))
			.willReturn(new CreateResult(new WorkerEventAck(EVENT_ID, EventStatus.OPEN), true));

		postEvent(VALID_BODY).andExpect(status().isCreated())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.status").value("OPEN"));
	}

	@Test
	@DisplayName("이미 받은 event_id면 200과 현재 상태")
	void alreadyExists() throws Exception {
		given(this.eventIngestService.create(any()))
			.willReturn(new CreateResult(new WorkerEventAck(EVENT_ID, EventStatus.ENDED), false));

		postEvent(VALID_BODY).andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.status").value("ENDED"));
	}

	@Test
	@DisplayName("동시 저장으로 PK가 겹치면 다시 조회해서 먼저 저장된 이벤트로 200")
	void duplicateKeyThenFound() throws Exception {
		given(this.eventIngestService.create(any())).willThrow(new DataIntegrityViolationException("Duplicate entry"));
		given(this.eventIngestService.findAck(EVENT_ID))
			.willReturn(Optional.of(new WorkerEventAck(EVENT_ID, EventStatus.OPEN)));

		postEvent(VALID_BODY).andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.status").value("OPEN"));
	}

	@Test
	@DisplayName("제약 위반인데 그 이벤트가 없으면 재전송이 아니므로 500 (내부 내용은 응답에 넣지 않음)")
	void integrityViolationWithoutEvent() throws Exception {
		given(this.eventIngestService.create(any())).willThrow(new DataIntegrityViolationException("other"));
		given(this.eventIngestService.findAck(EVENT_ID)).willReturn(Optional.empty());

		postEvent(VALID_BODY).andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
	}

	@Test
	@DisplayName("워커 키가 틀리면 401 UNAUTHORIZED, 서비스는 호출되지 않는다 (키 없음·JWT만은 WorkerApiSecurityTest)")
	void wrongWorkerKey() throws Exception {
		this.mockMvc
			.perform(post("/api/events").header(WorkerApiKeyFilter.HEADER, "wrong-key")
				.contentType(MediaType.APPLICATION_JSON)
				.content(VALID_BODY))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		then(this.eventIngestService).should(never()).create(any());
	}

	@Test
	@DisplayName("필수 값이 모두 없으면 400 INVALID_REQUEST와 8개 칸의 errors (snake_case 이름)")
	void allRequiredMissing() throws Exception {
		postEvent("{}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[*].field").value(containsInAnyOrder("event_id", "camera_id", "zone_id",
					"level", "action", "started_at", "confidence", "model_version")));
		then(this.eventIngestService).should(never()).create(any());
	}

	@Test
	@DisplayName("event_id가 UUID v4가 아니면 400 (대문자, v1 형식)")
	void invalidEventId() throws Exception {
		postEvent(bodyWith(EVENT_ID, EVENT_ID.toUpperCase())).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].field").value(hasItem("event_id")));
		postEvent(bodyWith(EVENT_ID, "8f1c2a7e-3b9d-1f4e-9a51-2c6d0e7b1a10")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].field").value(hasItem("event_id")));
	}

	@Test
	@DisplayName("confidence가 0~1 밖이면 400")
	void confidenceOutOfRange() throws Exception {
		postEvent(bodyWith("\"confidence\": 0.91", "\"confidence\": 1.01")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("confidence"));
		postEvent(bodyWith("\"confidence\": 0.91", "\"confidence\": -0.1")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("confidence"));
	}

	@Test
	@DisplayName("model_version이 50자를 넘으면 400")
	void modelVersionTooLong() throws Exception {
		postEvent(bodyWith("door-gru-0.1", "m".repeat(51))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("model_version"));
	}

	@Test
	@DisplayName("enum에 없는 level·action이면 400 INVALID_REQUEST")
	void unknownEnum() throws Exception {
		postEvent(bodyWith("\"SUSPECT\"", "\"DANGER\"")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		postEvent(bodyWith("\"INTRUSION_ATTEMPT\"", "\"RUNNING\"")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("시각에 오프셋이 없거나 형식이 틀리면 400 INVALID_REQUEST (contracts 1.2)")
	void invalidTime() throws Exception {
		postEvent(bodyWith("2026-11-02T22:14:05+09:00", "2026-11-02T22:14:05")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		postEvent(bodyWith("2026-11-02T22:14:05+09:00", "2026/11/02 22:14")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("받지 않는 필드(ended_at, clip_url)가 와도 무시하고 처리한다")
	void ignoresEndedAtAndClipUrl() throws Exception {
		given(this.eventIngestService.create(any()))
			.willReturn(new CreateResult(new WorkerEventAck(EVENT_ID, EventStatus.OPEN), true));

		postEvent(bodyWith("\"model_version\": \"door-gru-0.1\",", """
				"model_version": "door-gru-0.1",
				"ended_at": "2026-11-02T22:14:48+09:00",
				"clip_url": "http://example.com/x.mp4",
				""")).andExpect(status().isCreated());
	}

	// ---- PATCH /api/events/{event_id} (contracts 3.2, openapi WorkerEventUpdate) ----

	private ResultActions patchEvent(String body) throws Exception {
		return this.mockMvc.perform(patch("/api/events/" + EVENT_ID).header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	@Test
	@DisplayName("PATCH 성공: 200과 갱신된 이벤트(WorkerEvent 10개 필드, 시각은 +09:00)")
	void patchOk() throws Exception {
		given(this.eventIngestService.update(eq(EVENT_ID), any()))
			.willReturn(new WorkerEventResponse(EVENT_ID, "cam-01", "zone-201-door", EventLevel.SUSPECT,
					EventAction.INTRUSION_ATTEMPT, EventStatus.ENDED, OffsetDateTime.parse("2026-11-02T22:14:05+09:00"),
					OffsetDateTime.parse("2026-11-02T22:14:48+09:00"), new BigDecimal("0.950"), "door-gru-0.1"));

		patchEvent("{\"ended_at\": \"2026-11-02T22:14:48+09:00\", \"confidence\": 0.95}").andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.camera_id").value("cam-01"))
			.andExpect(jsonPath("$.zone_id").value("zone-201-door"))
			.andExpect(jsonPath("$.level").value("SUSPECT"))
			.andExpect(jsonPath("$.action").value("INTRUSION_ATTEMPT"))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.started_at").value("2026-11-02T22:14:05+09:00"))
			.andExpect(jsonPath("$.ended_at").value("2026-11-02T22:14:48+09:00"))
			.andExpect(jsonPath("$.confidence").value(0.95))
			.andExpect(jsonPath("$.model_version").value("door-gru-0.1"));
	}

	@Test
	@DisplayName("PATCH 빈 본문이나 모든 값이 null이면 400 INVALID_REQUEST (minProperties 1), 응답 원문에 errors 키가 아예 없음")
	void patchEmpty() throws Exception {
		String raw = patchEvent("{}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.message").value("바꿀 값이 없습니다"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		// jsonPath doesNotExist는 "errors": null도 통과시키므로 원문으로 확인
		assertThat(raw).doesNotContain("\"errors\"");
		patchEvent("{\"ended_at\": null, \"confidence\": null}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		then(this.eventIngestService).should(never()).update(any(), any());
	}

	@Test
	@DisplayName("PATCH action만 오면 400과 errors[action] (action은 level과 함께만), @Valid 실패와 같은 문구")
	void patchActionWithoutLevel() throws Exception {
		patchEvent("{\"action\": \"INTRUSION_ATTEMPT\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.message").value("입력값을 확인해 주세요."))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("action"));
		then(this.eventIngestService).should(never()).update(any(), any());
	}

	@Test
	@DisplayName("PATCH level이 SUSPECT가 아니면 400과 errors[level] (등급은 내리지 않음)")
	void patchLevelNotSuspect() throws Exception {
		patchEvent("{\"level\": \"CAUTION\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("level"));
		then(this.eventIngestService).should(never()).update(any(), any());
	}

	@Test
	@DisplayName("PATCH confidence가 0~1 밖이거나 ended_at 형식이 틀리면 400")
	void patchInvalidValues() throws Exception {
		patchEvent("{\"confidence\": 1.5}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("confidence"));
		patchEvent("{\"ended_at\": \"2026-11-02T22:14:48\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		then(this.eventIngestService).should(never()).update(any(), any());
	}

	@Test
	@DisplayName("PATCH에 워커 키가 틀리거나 JWT만 보내면 401, 서비스는 호출되지 않는다")
	void patchUnauthorized() throws Exception {
		String body = "{\"ended_at\": \"2026-11-02T22:14:48+09:00\"}";
		this.mockMvc
			.perform(patch("/api/events/" + EVENT_ID).header(WorkerApiKeyFilter.HEADER, "wrong-key")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		this.mockMvc
			.perform(patch("/api/events/" + EVENT_ID).header(HttpHeaders.AUTHORIZATION, bearer(this.resident))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		then(this.eventIngestService).should(never()).update(any(), any());
	}

	@Test
	@DisplayName("debug는 객체 그대로 서비스에 넘기고, 없거나 null이면 저장값도 null")
	void debugPassedThrough() throws Exception {
		given(this.eventIngestService.create(any()))
			.willReturn(new CreateResult(new WorkerEventAck(EVENT_ID, EventStatus.OPEN), true));
		ArgumentCaptor<WorkerEventCreateRequest> captor = ArgumentCaptor.forClass(WorkerEventCreateRequest.class);

		postEvent(VALID_BODY).andExpect(status().isCreated());
		postEvent(bodyWith("{ \"track_id\": 3, \"fine_code\": null }", "null")).andExpect(status().isCreated());

		then(this.eventIngestService).should(org.mockito.Mockito.times(2)).create(captor.capture());
		assertThat(captor.getAllValues().get(0).debugJson()).contains("\"track_id\":3");
		assertThat(captor.getAllValues().get(1).debugJson()).isNull();
	}

}
