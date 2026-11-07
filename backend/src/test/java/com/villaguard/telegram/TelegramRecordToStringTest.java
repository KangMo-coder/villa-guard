package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 연결 코드·chat_id를 담는 record는 toString에서 값을 가린다 (로그에 찍혀도 새지 않게).
 */
class TelegramRecordToStringTest {

	private static final String CODE = "Ab3dEf9hJk2mNp4qRs6tUv8wXy0zAb1c";

	@Test
	@DisplayName("TelegramLinkStart: 딥링크의 연결 코드를 가린다. 응답 값 자체는 그대로")
	void linkStartHidesCode() {
		TelegramLinkStart start = TelegramLinkStart.of("https://t.me/villa_guard_bot?start=" + CODE,
				LocalDateTime.of(2026, 11, 2, 21, 10, 0));

		assertThat(start.toString()).doesNotContain(CODE).contains("https://t.me/villa_guard_bot?start=(가림)");
		assertThat(start.deepLink()).endsWith(CODE);
	}

	@Test
	@DisplayName("TelegramUpdate: 메시지 글(/start 코드)과 chat_id를 가린다")
	void updateHidesCodeAndChatId() {
		TelegramUpdate update = new TelegramUpdate(101L, new TelegramUpdate.Message(5L, 1762300000L,
				new TelegramUpdate.Chat(920100003L, "private"), "/start " + CODE));

		assertThat(update.toString()).doesNotContain(CODE)
			.doesNotContain("920100003")
			.contains("updateId=101")
			.contains("type=private");
		assertThat(update.message().text()).isEqualTo("/start " + CODE);
		assertThat(update.message().chat().id()).isEqualTo(920100003L);
	}

}
