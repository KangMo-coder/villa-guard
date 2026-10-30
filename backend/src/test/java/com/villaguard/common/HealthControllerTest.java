package com.villaguard.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;

/**
 * GET /health (인증 없음, 배포 헬스 체크)
 */
class HealthControllerTest extends WebSecurityTestSupport {

	@Test
	@DisplayName("인증 없이 200 {status: UP}")
	void health() throws Exception {
		this.mockMvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
	}

	@Test
	@DisplayName("잘못된 토큰이 붙어 있어도 200")
	void healthIgnoresToken() throws Exception {
		this.mockMvc.perform(get("/health").header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
			.andExpect(status().isOk());
	}

}
