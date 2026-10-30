package com.villaguard.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * 워커 API의 X-Worker-Key 인증 (contracts 1.1).
 * 워커 키로는 주민·운영자 API를, JWT로는 워커 API를 호출할 수 없다.
 */
class WorkerApiSecurityTest extends WebSecurityTestSupport {

	/** application-test.yml의 app.worker.api-key */
	private static final String WORKER_KEY = "test-only-worker-key-0123456789abcdefghij";

	private static final String MSG_WORKER_UNAUTHORIZED = "워커 키가 올바르지 않습니다";

	@Test
	@DisplayName("워커 키 없이 호출하면 401")
	void noKey() throws Exception {
		this.mockMvc.perform(post("/api/events").contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
			.andExpect(jsonPath("$.message").value(MSG_WORKER_UNAUTHORIZED));
	}

	@Test
	@DisplayName("워커 키가 틀리면 401")
	void wrongKey() throws Exception {
		this.mockMvc.perform(get("/api/cameras/cam-01/config").header(WorkerApiKeyFilter.HEADER, "wrong-key"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	@DisplayName("JWT(주민 토큰)로 워커 API를 호출하면 401")
	void jwtCannotCallWorkerApi() throws Exception {
		this.mockMvc
			.perform(post("/api/events").header(HttpHeaders.AUTHORIZATION, bearer(this.resident))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	@DisplayName("워커 키로 주민·운영자 API를 호출하면 401")
	void workerKeyCannotCallUserApi() throws Exception {
		this.mockMvc.perform(get("/api/me").header(WorkerApiKeyFilter.HEADER, WORKER_KEY))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.message").value(MSG_UNAUTHORIZED));
	}

	@Test
	@DisplayName("같은 경로라도 메서드가 다르면 다른 체인: GET /api/events/{id}는 워커 키로 호출할 수 없다")
	void samePathDifferentMethod() throws Exception {
		this.mockMvc
			.perform(get("/api/events/8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10").header(WorkerApiKeyFilter.HEADER,
					WORKER_KEY))
			.andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("워커 키가 맞으면 보안을 통과한다 (기능은 BE-4·BE-8·BE-9에서 구현)")
	void validKeyPasses() throws Exception {
		this.mockMvc.perform(get("/api/cameras/cam-01/config").header(WorkerApiKeyFilter.HEADER, WORKER_KEY))
			.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403));
		this.mockMvc
			.perform(post("/api/events").header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403));
	}

}
