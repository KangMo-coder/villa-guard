package com.villaguard.auth;

import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * POST /api/auth/login (api-conventions 3.1, openapi LoginResponse)
 */
class AuthControllerTest extends WebSecurityTestSupport {

	private static String body(String loginId, String password) {
		return """
				{"login_id": "%s", "password": "%s"}
				""".formatted(loginId, password);
	}

	@Test
	@DisplayName("로그인 성공: 토큰과 사용자 정보를 응답 본문으로 주고, 그 토큰으로 /api/me를 호출할 수 있다")
	void loginSuccess() throws Exception {
		MvcResult result = this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content(body(RESIDENT_LOGIN_ID, PASSWORD)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.access_token").value(not(emptyOrNullString())))
			.andExpect(jsonPath("$.token_type").value("Bearer"))
			.andExpect(jsonPath("$.expires_in").value(604800))
			.andExpect(jsonPath("$.user.user_id").value(RESIDENT_ID))
			.andExpect(jsonPath("$.user.role").value("RESIDENT"))
			.andExpect(jsonPath("$.user.unit_id").value(UNIT_ID))
			.andReturn();

		String token = JsonPath.read(result.getResponse().getContentAsString(), "$.access_token");
		this.mockMvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.user_id").value(RESIDENT_ID));
	}

	@Test
	@DisplayName("운영자 로그인: role은 OPERATOR, unit_id는 null로 내려간다")
	void operatorLogin() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content(body(OPERATOR_LOGIN_ID, PASSWORD)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.user.role").value("OPERATOR"))
			.andExpect(jsonPath("$.user").value(hasKey("unit_id")))
			.andExpect(jsonPath("$.user.unit_id").value(nullValue()));
	}

	@Test
	@DisplayName("로그인 실패: 비밀번호가 틀리면 401 LOGIN_FAILED")
	void wrongPassword() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content(body(RESIDENT_LOGIN_ID, "wrong-password")))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("LOGIN_FAILED"))
			.andExpect(jsonPath("$.message").value("아이디 또는 비밀번호를 확인해 주세요."));
	}

	@Test
	@DisplayName("로그인 실패: 없는 아이디도 비밀번호 오류와 같은 401 LOGIN_FAILED (어느 쪽이 틀렸는지 알리지 않음)")
	void unknownLoginId() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content(body("nobody", PASSWORD)))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("LOGIN_FAILED"))
			.andExpect(jsonPath("$.message").value("아이디 또는 비밀번호를 확인해 주세요."));
	}

	@Test
	@DisplayName("로그인 실패: BCrypt 한도(72바이트)를 넘는 100자 비밀번호도 500이 아니라 401 LOGIN_FAILED (#60 리뷰)")
	void tooLongPassword() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content(body(RESIDENT_LOGIN_ID, "a".repeat(100))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("LOGIN_FAILED"));
	}

	@Test
	@DisplayName("입력 오류: 아이디가 비어 있으면 400 INVALID_REQUEST와 칸별 errors(login_id)")
	void blankLoginId() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body("", PASSWORD)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("login_id"))
			.andExpect(jsonPath("$.errors[0].reason").value("아이디를 입력해 주세요."));
	}

	@Test
	@DisplayName("입력 오류: JSON 형식이 깨지면 400 INVALID_REQUEST")
	void malformedJson() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"login_id\": "))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("만료된 토큰이 헤더에 남아 있어도 로그인은 처리된다 (로그인 경로는 Authorization 헤더를 보지 않음)")
	void loginIgnoresStaleToken() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").header(HttpHeaders.AUTHORIZATION, expiredBearer(this.resident))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body(RESIDENT_LOGIN_ID, PASSWORD)))
			.andExpect(status().isOk());
	}

}
