package com.villaguard.common;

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
 * 공통 오류 형식 {code, message} (api-conventions 6장, #60 리뷰 반영)
 */
class ErrorResponseTest extends WebSecurityTestSupport {

	@Test
	@DisplayName("405: 메서드가 다르면 METHOD_NOT_ALLOWED와 고정 한국어 문구")
	void methodNotAllowed() throws Exception {
		this.mockMvc.perform(post("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isMethodNotAllowed())
			.andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
			.andExpect(jsonPath("$.message").value("지원하지 않는 요청 방식이에요."));
	}

	@Test
	@DisplayName("415: JSON이 아닌 Content-Type이면 UNSUPPORTED_MEDIA_TYPE와 고정 한국어 문구")
	void unsupportedMediaType() throws Exception {
		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.TEXT_PLAIN).content("login_id=resident201"))
			.andExpect(status().isUnsupportedMediaType())
			.andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"))
			.andExpect(jsonPath("$.message").value("지원하지 않는 요청 형식이에요."));
	}

	@Test
	@DisplayName("Swagger가 꺼져 있으면(배포) openapi.yaml은 미로그인 401")
	void openApiBlockedWithoutLogin() throws Exception {
		this.mockMvc.perform(get("/openapi.yaml"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	@DisplayName("Swagger가 꺼져 있으면(배포) openapi.yaml·Swagger UI는 로그인해도 403")
	void openApiBlockedForLoggedInUser() throws Exception {
		this.mockMvc.perform(get("/openapi.yaml").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mockMvc.perform(get("/swagger-ui/index.html").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isForbidden());
	}

}
