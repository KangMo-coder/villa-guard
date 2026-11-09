package com.villaguard.clip;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

/**
 * POST /api/events/{event_id}/clip 요청 형식·입력 규칙·오류 응답 (contracts 3.3). 저장·DB 기록은 ClipUploadDbTest.
 * 파트 이름과 시각 형식은 워커(#75 backend_client.py·worker.py)가 보내는 것과 같다: file(video/mp4), clip_started_at, clip_ended_at.
 */
class WorkerClipControllerTest extends WebSecurityTestSupport {

	/** application-test.yml의 app.worker.api-key */
	private static final String WORKER_KEY = "test-only-worker-key-0123456789abcdefghij";

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final String URL = "/api/events/" + EVENT_ID + "/clip";

	private static MockMultipartFile clipFile(byte[] content) {
		return new MockMultipartFile("file", "clip.mp4", "video/mp4", content);
	}

	private MockMultipartHttpServletRequestBuilder request(MockMultipartFile file, String startedAt, String endedAt) {
		MockMultipartHttpServletRequestBuilder builder = multipart(URL);
		if (file != null) {
			builder.file(file);
		}
		if (startedAt != null) {
			builder.param("clip_started_at", startedAt);
		}
		if (endedAt != null) {
			builder.param("clip_ended_at", endedAt);
		}
		builder.header(WorkerApiKeyFilter.HEADER, WORKER_KEY);
		return builder;
	}

	private ResultActions upload(MockMultipartFile file, String startedAt, String endedAt) throws Exception {
		return this.mockMvc.perform(request(file, startedAt, endedAt));
	}

	private static void expectInvalid(ResultActions result) throws Exception {
		result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("201 {event_id, clip_ready: true}. 시각은 KST로 바꿔 서비스에 넘긴다 (+09:00과 Z 모두)")
	void created() throws Exception {
		upload(clipFile(ClipTestFiles.mp4(1024)), "2026-11-02T22:14:00+09:00", "2026-11-02T13:14:53Z")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.clip_ready").value(true));

		verify(this.clipUploadService).upload(eq(EVENT_ID), any(MultipartFile.class),
				eq(LocalDateTime.of(2026, 11, 2, 22, 14, 0)), eq(LocalDateTime.of(2026, 11, 2, 22, 14, 53)));
	}

	@Test
	@DisplayName("시작과 끝이 같은 시각이면 받는다")
	void sameStartAndEnd() throws Exception {
		upload(clipFile(ClipTestFiles.mp4(64)), "2026-11-02T22:14:00+09:00", "2026-11-02T22:14:00+09:00")
			.andExpect(status().isCreated());
	}

	@Test
	@DisplayName("file 파트가 없으면 400")
	void missingFile() throws Exception {
		expectInvalid(upload(null, "2026-11-02T22:14:00+09:00", "2026-11-02T22:14:53+09:00"));
		verify(this.clipUploadService, never()).upload(any(), any(), any(), any());
	}

	@Test
	@DisplayName("clip_started_at·clip_ended_at이 없으면 400")
	void missingTimes() throws Exception {
		expectInvalid(upload(clipFile(ClipTestFiles.mp4(64)), null, "2026-11-02T22:14:53+09:00"));
		expectInvalid(upload(clipFile(ClipTestFiles.mp4(64)), "2026-11-02T22:14:00+09:00", null));
	}

	@Test
	@DisplayName("시각 형식이 틀리면 400")
	void badTimeFormat() throws Exception {
		expectInvalid(upload(clipFile(ClipTestFiles.mp4(64)), "어제", "2026-11-02T22:14:53+09:00"));
	}

	@Test
	@DisplayName("빈 파일, MP4가 아닌 파일, 끝이 시작보다 앞서면 400 + errors (저장하지 않음)")
	void invalidContent() throws Exception {
		upload(clipFile(new byte[0]), "2026-11-02T22:14:00+09:00", "2026-11-02T22:14:53+09:00")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("file"));

		upload(clipFile(ClipTestFiles.notMp4()), "2026-11-02T22:14:00+09:00", "2026-11-02T22:14:53+09:00")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("file"))
			.andExpect(jsonPath("$.errors[0].reason").value("MP4 파일만 올릴 수 있어요."));

		upload(clipFile(ClipTestFiles.notMp4()), "2026-11-02T22:14:53+09:00", "2026-11-02T22:14:00+09:00")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors", hasSize(2)))
			.andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("file", "clip_ended_at")));

		verify(this.clipUploadService, never()).upload(any(), any(), any(), any());
	}

	@Test
	@DisplayName("없는 이벤트는 404")
	void notFound() throws Exception {
		willThrow(new ApiException(ErrorCode.NOT_FOUND)).given(this.clipUploadService)
			.upload(eq(EVENT_ID), any(), any(), any());

		upload(clipFile(ClipTestFiles.mp4(64)), "2026-11-02T22:14:00+09:00", "2026-11-02T22:14:53+09:00")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	@DisplayName("업로드 크기 초과 예외는 413 PAYLOAD_TOO_LARGE + 계약 문구 (실제 Tomcat 한도는 ClipUploadSizeLimitDbTest)")
	void tooLarge() throws Exception {
		willThrow(new MaxUploadSizeExceededException(ClipUploadRules.MAX_CLIP_BYTES)).given(this.clipUploadService)
			.upload(eq(EVENT_ID), any(), any(), any());

		upload(clipFile(ClipTestFiles.mp4(64)), "2026-11-02T22:14:00+09:00", "2026-11-02T22:14:53+09:00")
			.andExpect(status().isContentTooLarge())
			.andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"))
			.andExpect(jsonPath("$.message").value("클립은 50MB 이하만 올릴 수 있습니다"));
	}

	@Test
	@DisplayName("X-Worker-Key가 없거나 틀리면 401, JWT로는 호출할 수 없음 (contracts 1.1)")
	void unauthorized() throws Exception {
		MockMultipartFile file = clipFile(ClipTestFiles.mp4(64));
		this.mockMvc
			.perform(multipart(URL).file(file)
				.param("clip_started_at", "2026-11-02T22:14:00+09:00")
				.param("clip_ended_at", "2026-11-02T22:14:53+09:00"))
			.andExpect(status().isUnauthorized());
		this.mockMvc
			.perform(multipart(URL).file(file)
				.param("clip_started_at", "2026-11-02T22:14:00+09:00")
				.param("clip_ended_at", "2026-11-02T22:14:53+09:00")
				.header(WorkerApiKeyFilter.HEADER, "wrong-key"))
			.andExpect(status().isUnauthorized());
		this.mockMvc
			.perform(multipart(URL).file(file)
				.param("clip_started_at", "2026-11-02T22:14:00+09:00")
				.param("clip_ended_at", "2026-11-02T22:14:53+09:00")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isUnauthorized());
		verify(this.clipUploadService, never()).upload(any(), any(), any(), any());
	}

	@Test
	@DisplayName("multipart가 아니면 415")
	void notMultipart() throws Exception {
		this.mockMvc
			.perform(post(URL).header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isUnsupportedMediaType())
			.andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
	}

}
