package com.villaguard.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;

import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * 주민·운영자 API의 인증(401)과 역할 권한(403) (api-conventions 2·3장, D-09).
 * 기능이 있는 경로는 보안을 통과하면 401·403이 아닌 것으로 확인한다(서비스는 목).
 * 이벤트 상세(/api/events/{id})는 BE-10부터 GET이 있어 405가 아니라 로그인만 확인한다. 세대 권한(403)은 서비스에서 확인한다.
 */
class UserApiSecurityTest extends WebSecurityTestSupport {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	@Nested
	@DisplayName("401 UNAUTHORIZED")
	class Unauthorized {

		@Test
		@DisplayName("토큰 없이 호출")
		void noToken() throws Exception {
			UserApiSecurityTest.this.mockMvc.perform(get("/api/me"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
				.andExpect(jsonPath("$.message").value(MSG_UNAUTHORIZED));
		}

		@Test
		@DisplayName("JWT 형식이 아닌 토큰")
		void malformedToken() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}

		@Test
		@DisplayName("다른 키로 서명한 토큰")
		void foreignSignature() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, foreignSignedBearer(resident)))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}

		@Test
		@DisplayName("만료된 토큰")
		void expiredToken() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, expiredBearer(resident)))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}

		@Test
		@DisplayName("token_version을 올리면 기존 토큰은 401 (D-09 강제 만료)")
		void tokenVersionMismatch() throws Exception {
			String token = bearer(resident);
			resident.expireTokens();
			UserApiSecurityTest.this.mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, token))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}

		@Test
		@DisplayName("토큰의 사용자가 DB에 없으면 401")
		void deletedUser() throws Exception {
			String token = bearer(resident);
			given(userRepository.findById(RESIDENT_ID)).willReturn(Optional.empty());
			UserApiSecurityTest.this.mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, token))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}

		@Test
		@DisplayName("알림 링크로 들어온 미로그인 사용자: 이벤트 상세도 리다이렉트 없이 401 JSON (FE가 로그인 후 원래 화면으로 복귀)")
		void eventDetailWithoutLogin() throws Exception {
			UserApiSecurityTest.this.mockMvc.perform(get("/api/events/" + EVENT_ID))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}

	}

	@Nested
	@DisplayName("403 FORBIDDEN (역할 권한 없음)")
	class Forbidden {

		@Test
		@DisplayName("주민이 운영자 API 호출")
		void residentCallsOperatorApi() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/operator/reports").header(HttpHeaders.AUTHORIZATION, bearer(resident)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"))
				.andExpect(jsonPath("$.message").value(MSG_FORBIDDEN));
		}

		@Test
		@DisplayName("운영자가 주민 전용 /api/me 하위 API 호출")
		void operatorCallsResidentApi() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/me/events").header(HttpHeaders.AUTHORIZATION, bearer(operator)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		}

		@Test
		@DisplayName("운영자가 이벤트 응답 API 호출")
		void operatorCallsResponse() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(post("/api/events/" + EVENT_ID + "/response")
					.header(HttpHeaders.AUTHORIZATION, bearer(operator))
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"response\": \"UNSURE\"}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		}

		@Test
		@DisplayName("운영자가 오탐 신고 API 호출")
		void operatorCallsReport() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(post("/api/events/" + EVENT_ID + "/report")
					.header(HttpHeaders.AUTHORIZATION, bearer(operator))
					.contentType(MediaType.APPLICATION_JSON)
					.content("{}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		}

	}

	@Nested
	@DisplayName("권한이 맞으면 보안을 통과한다 (401·403이 아님)")
	class Allowed {

		@Test
		@DisplayName("운영자 → 운영자 API (BE-8 신고 목록, 401·403이 아님)")
		void operatorCallsOperatorApi() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/operator/reports").header(HttpHeaders.AUTHORIZATION, bearer(operator)))
				.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403));
		}

		@Test
		@DisplayName("주민 → 주민 전용 API (U03 내 세대 이벤트 목록, 401·403이 아님)")
		void residentCallsResidentApi() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/me/events").header(HttpHeaders.AUTHORIZATION, bearer(resident)))
				.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403));
		}

		@Test
		@DisplayName("운영자 → 이벤트 상세(공용)")
		void operatorCallsEventDetail() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/events/" + EVENT_ID).header(HttpHeaders.AUTHORIZATION, bearer(operator)))
				.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403, 405));
		}

		@Test
		@DisplayName("주민 → 이벤트 상세(공용, BE-10 GET). 세대 권한은 서비스에서 확인")
		void residentCallsEventDetail() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(get("/api/events/" + EVENT_ID).header(HttpHeaders.AUTHORIZATION, bearer(resident)))
				.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403, 405));
		}

		@Test
		@DisplayName("주민 → 응답·오탐 신고 (BE-10)")
		void residentCallsResponseAndReport() throws Exception {
			UserApiSecurityTest.this.mockMvc
				.perform(post("/api/events/" + EVENT_ID + "/response")
					.header(HttpHeaders.AUTHORIZATION, bearer(resident))
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"response\": \"UNSURE\"}"))
				.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403, 405));
			UserApiSecurityTest.this.mockMvc
				.perform(post("/api/events/" + EVENT_ID + "/report")
					.header(HttpHeaders.AUTHORIZATION, bearer(resident))
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"reason\": \"OTHER\", \"training_consent\": false}"))
				.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403, 405));
		}

	}

}
