package com.villaguard.clip;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;

/**
 * GET /api/clips/{event_id} 로컬 재생 응답 (openapi streamClip). 서명 확인 규칙은 ClipPlaybackServiceTest·LocalClipStorageTest.
 */
class ClipPlaybackControllerTest extends WebSecurityTestSupport {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final String URL = "/api/clips/" + EVENT_ID + "?expires=1793582400&signature=abc";

	private final byte[] clip = ClipTestFiles.mp4(100);

	private void givenClip() {
		given(this.clipPlaybackService.open(EVENT_ID, 1793582400L, "abc")).willReturn(new ByteArrayResource(this.clip) {
			@Override
			public String getFilename() {
				return "clip.mp4";
			}
		});
	}

	@Test
	@DisplayName("로그인 없이 200 video/mp4 전체. 캐시에 남기지 않음(no-store)")
	void full() throws Exception {
		givenClip();
		this.mockMvc.perform(get(URL))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_TYPE, "video/mp4"))
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
			.andExpect(content().bytes(this.clip));
	}

	@Test
	@DisplayName("Range 요청은 206 + Content-Range (브라우저 탐색)")
	void range() throws Exception {
		givenClip();
		this.mockMvc.perform(get(URL).header(HttpHeaders.RANGE, "bytes=10-19"))
			.andExpect(status().isPartialContent())
			.andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 10-19/100"))
			.andExpect(content().bytes(Arrays.copyOfRange(this.clip, 10, 20)));
	}

	@Test
	@DisplayName("만료·위조된 JWT가 붙어 있어도 무시하고 서명으로만 판단한다 (PUBLIC_API)")
	void ignoresAuthorizationHeader() throws Exception {
		givenClip();
		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, expiredBearer(this.resident)))
			.andExpect(status().isOk());
	}

	@Test
	@DisplayName("서명 불일치·만료는 401 UNAUTHORIZED")
	void badSignature() throws Exception {
		given(this.clipPlaybackService.open(EVENT_ID, 1793582400L, "abc"))
			.willThrow(new ApiException(ErrorCode.UNAUTHORIZED, "재생 주소가 만료됐거나 올바르지 않아요. 이벤트를 다시 열어 주세요."));
		this.mockMvc.perform(get(URL))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	@DisplayName("expires·signature가 없거나 expires가 숫자가 아니면 400")
	void missingParams() throws Exception {
		this.mockMvc.perform(get("/api/clips/" + EVENT_ID + "?expires=1793582400")).andExpect(status().isBadRequest());
		this.mockMvc.perform(get("/api/clips/" + EVENT_ID + "?signature=abc")).andExpect(status().isBadRequest());
		this.mockMvc.perform(get("/api/clips/" + EVENT_ID + "?expires=soon&signature=abc"))
			.andExpect(status().isBadRequest());
	}

}
