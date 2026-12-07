package com.villaguard.settings;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * U07 /api/me/settings 응답 형식·입력 검증·권한 (openapi getMySettings·updateMySettings).
 * 저장·잠금·알림 대상 연결은 AlertSettingsApiDbTest.
 */
class AlertSettingsControllerTest extends WebSecurityTestSupport {

	private static final String PATH = "/api/me/settings";

	/** openapi updateMySettings 400 예시. 신고 API의 "학습 활용 동의 여부를 선택해 주세요."와 같은 말투 */
	private static final String MSG_REQUIRED = "주의 알림 수신 여부를 선택해 주세요.";

	private ResultActions patchJson(String token, String json) throws Exception {
		return this.mockMvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json));
	}

	@Test
	@DisplayName("GET: 200 {caution_alert_enabled: false} (필드 하나만)")
	void getSettings() throws Exception {
		given(this.alertSettingsService.get(RESIDENT_ID)).willReturn(new AlertSettings(false));

		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":false}""", true));
	}

	@Test
	@DisplayName("PATCH: true를 보내면 서비스에 true를 넘기고 200 {caution_alert_enabled: true}")
	void enable() throws Exception {
		given(this.alertSettingsService.update(RESIDENT_ID, true)).willReturn(new AlertSettings(true));

		patchJson(bearer(this.resident), "{\"caution_alert_enabled\": true}").andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":true}""", true));
		then(this.alertSettingsService).should().update(RESIDENT_ID, true);
	}

	@Test
	@DisplayName("PATCH: false를 보내면 서비스에 false를 넘기고 200 {caution_alert_enabled: false}")
	void disable() throws Exception {
		given(this.alertSettingsService.update(RESIDENT_ID, false)).willReturn(new AlertSettings(false));

		patchJson(bearer(this.resident), "{\"caution_alert_enabled\": false}").andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":false}""", true));
		then(this.alertSettingsService).should().update(RESIDENT_ID, false);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "{\"caution_alert_enabled\": \"true\"}", "{\"caution_alert_enabled\": 1}" })
	@DisplayName("PATCH: 문자열 \"true\"·숫자 1은 Jackson 기본 변환으로 true가 되어 200, 서비스에 true를 넘긴다 (README U07 절의 동작)")
	void lenientTrue(String json) throws Exception {
		given(this.alertSettingsService.update(RESIDENT_ID, true)).willReturn(new AlertSettings(true));

		patchJson(bearer(this.resident), json).andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":true}""", true));
		then(this.alertSettingsService).should().update(RESIDENT_ID, true);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "{}", "{\"caution_alert_enabled\": null}" })
	@DisplayName("PATCH: 필드가 없거나 null이면 400 INVALID_REQUEST, errors에 caution_alert_enabled, 서비스 호출 없음")
	void requiredField(String json) throws Exception {
		patchJson(bearer(this.resident), json).andExpect(status().isBadRequest())
			.andExpect(content().json("""
					{"code":"INVALID_REQUEST","message":"입력값을 확인해 주세요.",
					 "errors":[{"field":"caution_alert_enabled","reason":"%s"}]}""".formatted(MSG_REQUIRED), true));
		then(this.alertSettingsService).should(never()).update(anyLong(), anyBoolean());
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "{\"caution_alert_enabled\": \"yes\"}", "{\"caution_alert_enabled\": {}}", "", "[]",
			"not-json" })
	@DisplayName("PATCH: boolean으로 읽을 수 없는 값이나 깨진 본문은 400 INVALID_REQUEST (errors 없음, 신고 API의 모르는 사유와 같음)")
	void unreadableBody(String json) throws Exception {
		patchJson(bearer(this.resident), json).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors").doesNotExist());
		then(this.alertSettingsService).should(never()).update(anyLong(), anyBoolean());
	}

	@Test
	@DisplayName("운영자가 GET을 부르면 403 FORBIDDEN (/api/me 하위는 주민 전용)")
	void operatorGetForbidden() throws Exception {
		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isForbidden())
			.andExpect(content().json("""
					{"code":"FORBIDDEN","message":"%s"}""".formatted(MSG_FORBIDDEN), true));
		then(this.alertSettingsService).should(never()).get(anyLong());
	}

	@Test
	@DisplayName("운영자가 PATCH를 부르면 403 FORBIDDEN이고 바꾸지 않는다")
	void operatorPatchForbidden() throws Exception {
		patchJson(bearer(this.operator), "{\"caution_alert_enabled\": true}").andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		then(this.alertSettingsService).should(never()).update(anyLong(), anyBoolean());
	}

	@Test
	@DisplayName("토큰 없이 GET을 부르면 401 UNAUTHORIZED")
	void getWithoutToken() throws Exception {
		this.mockMvc.perform(get(PATH))
			.andExpect(status().isUnauthorized())
			.andExpect(content().json("""
					{"code":"UNAUTHORIZED","message":"%s"}""".formatted(MSG_UNAUTHORIZED), true));
	}

	@Test
	@DisplayName("토큰 없이 PATCH를 부르면 401 UNAUTHORIZED이고 바꾸지 않는다")
	void patchWithoutToken() throws Exception {
		this.mockMvc.perform(patch(PATH).contentType(MediaType.APPLICATION_JSON).content("{\"caution_alert_enabled\": true}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		then(this.alertSettingsService).should(never()).update(anyLong(), anyBoolean());
	}

}
