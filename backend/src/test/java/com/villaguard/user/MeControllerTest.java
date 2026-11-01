package com.villaguard.user;

import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;

/**
 * GET /api/me (openapi Me)
 */
class MeControllerTest extends WebSecurityTestSupport {

	@Test
	@DisplayName("주민: 계정·역할·세대·건물 정보")
	void resident() throws Exception {
		this.mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.user_id").value(RESIDENT_ID))
			.andExpect(jsonPath("$.login_id").value(RESIDENT_LOGIN_ID))
			.andExpect(jsonPath("$.role").value("RESIDENT"))
			.andExpect(jsonPath("$.unit.unit_id").value(UNIT_ID))
			.andExpect(jsonPath("$.unit.name").value("201호"))
			.andExpect(jsonPath("$.unit.building_id").value(BUILDING_ID))
			.andExpect(jsonPath("$.unit.building_name").value("샘플빌라"));
	}

	@Test
	@DisplayName("운영자: 세대가 없어서 unit은 null")
	void operator() throws Exception {
		this.mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.role").value("OPERATOR"))
			.andExpect(jsonPath("$").value(hasKey("unit")))
			.andExpect(jsonPath("$.unit").value(nullValue()));
	}

}
