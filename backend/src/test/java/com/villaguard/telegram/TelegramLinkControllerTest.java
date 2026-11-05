package com.villaguard.telegram;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;

/**
 * U07 /api/me/telegram 응답 형식·권한 (openapi startTelegramLink·getTelegramLink·deleteTelegramLink).
 * 코드 발급·상태 판단·잠금은 TelegramLinkServiceDbTest.
 */
class TelegramLinkControllerTest extends WebSecurityTestSupport {

	private static final String PATH = "/api/me/telegram";

	private static final LocalDateTime EXPIRES_AT = LocalDateTime.of(2026, 11, 2, 21, 10, 0);

	@Test
	@DisplayName("POST: 201 {status: PENDING, deep_link, expires_at(+09:00)}")
	void start() throws Exception {
		given(this.telegramLinkService.start(RESIDENT_ID)).willReturn(TelegramLinkStart
			.of("https://t.me/villa_guard_bot?start=Ab3dEf9hJk2mNp4qRs6tUv8wXy0zAb1c", EXPIRES_AT));

		this.mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isCreated())
			.andExpect(content().json("""
					{"status":"PENDING",
					 "deep_link":"https://t.me/villa_guard_bot?start=Ab3dEf9hJk2mNp4qRs6tUv8wXy0zAb1c",
					 "expires_at":"2026-11-02T21:10:00+09:00"}""", true));
	}

	@Test
	@DisplayName("POST: 이미 연결됐으면 409 TELEGRAM_ALREADY_LINKED")
	void startAlreadyLinked() throws Exception {
		given(this.telegramLinkService.start(RESIDENT_ID))
			.willThrow(new ApiException(ErrorCode.TELEGRAM_ALREADY_LINKED));

		this.mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isConflict())
			.andExpect(content().json("""
					{"code":"TELEGRAM_ALREADY_LINKED","message":"이미 텔레그램이 연결되어 있어요. 해제 후 다시 연결해 주세요."}""",
					true));
	}

	@Test
	@DisplayName("POST: 텔레그램이 꺼져 있으면 503 SERVICE_UNAVAILABLE (errors 없음)")
	void startDisabled() throws Exception {
		given(this.telegramLinkService.start(RESIDENT_ID))
			.willThrow(new ApiException(ErrorCode.SERVICE_UNAVAILABLE, TelegramLinkService.DISABLED_MESSAGE));

		this.mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
			.andExpect(jsonPath("$.message").value(TelegramLinkService.DISABLED_MESSAGE))
			.andExpect(jsonPath("$.errors").doesNotExist());
	}

	@Test
	@DisplayName("GET: 연결됨 → {status: LINKED, linked_at, expires_at: null}")
	void statusLinked() throws Exception {
		given(this.telegramLinkService.status(RESIDENT_ID))
			.willReturn(TelegramLinkStatus.linked(LocalDateTime.of(2026, 11, 2, 21, 0, 0)));

		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(content().json("""
					{"status":"LINKED","linked_at":"2026-11-02T21:00:00+09:00","expires_at":null}""", true));
	}

	@Test
	@DisplayName("GET: 연결 대기 → {status: PENDING, linked_at: null, expires_at}")
	void statusPending() throws Exception {
		given(this.telegramLinkService.status(RESIDENT_ID)).willReturn(TelegramLinkStatus.pending(EXPIRES_AT));

		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(content().json("""
					{"status":"PENDING","linked_at":null,"expires_at":"2026-11-02T21:10:00+09:00"}""", true));
	}

	@Test
	@DisplayName("GET: 코드 만료·미연결은 두 시각 모두 null (값이 없어도 키는 있음)")
	void statusExpiredAndNotLinked() throws Exception {
		given(this.telegramLinkService.status(RESIDENT_ID)).willReturn(TelegramLinkStatus.expired());
		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(content().json("""
					{"status":"EXPIRED","linked_at":null,"expires_at":null}""", true));

		given(this.telegramLinkService.status(RESIDENT_ID)).willReturn(TelegramLinkStatus.notLinked());
		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(content().json("""
					{"status":"NOT_LINKED","linked_at":null,"expires_at":null}""", true));
	}

	@Test
	@DisplayName("DELETE: 204, 본문 없음")
	void unlink() throws Exception {
		this.mockMvc.perform(delete(PATH).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isNoContent())
			.andExpect(content().string(""));

		then(this.telegramLinkService).should().unlink(RESIDENT_ID);
	}

	@Test
	@DisplayName("운영자는 세 요청 모두 403 (운영자 수신처는 설정값, D-10)")
	void operatorForbidden() throws Exception {
		String operatorToken = bearer(this.operator);
		this.mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, operatorToken))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, operatorToken))
			.andExpect(status().isForbidden());
		this.mockMvc.perform(delete(PATH).header(HttpHeaders.AUTHORIZATION, operatorToken))
			.andExpect(status().isForbidden());

		then(this.telegramLinkService).should(never()).start(anyLong());
		then(this.telegramLinkService).should(never()).unlink(anyLong());
	}

	@Test
	@DisplayName("토큰이 없으면 401")
	void unauthorized() throws Exception {
		this.mockMvc.perform(post(PATH)).andExpect(status().isUnauthorized());
		this.mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
		this.mockMvc.perform(delete(PATH)).andExpect(status().isUnauthorized());
	}

}
