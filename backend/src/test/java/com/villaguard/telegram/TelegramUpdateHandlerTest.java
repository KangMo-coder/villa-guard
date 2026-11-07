package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;

import com.villaguard.telegram.TelegramApiException.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.dao.DataIntegrityViolationException;

/**
 * 봇이 받은 메시지 처리 (아키텍처 흐름 C). /start {코드}만 연결을 시도하고 결과를 봇 메시지로 알린다.
 */
class TelegramUpdateHandlerTest {

	private static final long CHAT = 920100003L;

	private static final String CODE = "Ab3dEf9hJk2mNp4qRs6tUv8wXy0zAb1c";

	private final TelegramLinkService linkService = mock(TelegramLinkService.class);

	private final TelegramClient client = mock(TelegramClient.class);

	private final TelegramUpdateHandler handler = new TelegramUpdateHandler(this.linkService, this.client);

	private static TelegramUpdate message(String chatType, String text) {
		return new TelegramUpdate(1L,
				new TelegramUpdate.Message(5L, 1762300000L, new TelegramUpdate.Chat(CHAT, chatType), text));
	}

	@Test
	@DisplayName("/start {코드}: 연결하고 완료 메시지")
	void startLinks() {
		given(this.linkService.linkByCode(CODE, CHAT)).willReturn(TelegramLinkResult.LINKED);

		this.handler.handle(message("private", "/start " + CODE));

		then(this.client).should().sendMessage(CHAT, TelegramUpdateHandler.LINKED_MESSAGE);
	}

	@Test
	@DisplayName("/start@봇이름 {코드}도 같은 처리")
	void startWithBotName() {
		given(this.linkService.linkByCode(CODE, CHAT)).willReturn(TelegramLinkResult.LINKED);

		this.handler.handle(message("private", "/start@villa_guard_test_bot " + CODE));

		then(this.linkService).should().linkByCode(CODE, CHAT);
	}

	@Test
	@DisplayName("결과별 안내: 이미 연결, 만료(흐름 C 5번 문구), 다른 계정에 연결된 텔레그램")
	void resultMessages() {
		given(this.linkService.linkByCode(CODE, CHAT)).willReturn(TelegramLinkResult.ALREADY_LINKED,
				TelegramLinkResult.EXPIRED, TelegramLinkResult.CHAT_TAKEN);

		this.handler.handle(message("private", "/start " + CODE));
		this.handler.handle(message("private", "/start " + CODE));
		this.handler.handle(message("private", "/start " + CODE));

		then(this.client).should().sendMessage(CHAT, TelegramUpdateHandler.ALREADY_LINKED_MESSAGE);
		then(this.client).should().sendMessage(CHAT, "링크가 만료됐어요. 웹에서 다시 연결해 주세요.");
		then(this.client).should().sendMessage(CHAT, TelegramUpdateHandler.CHAT_TAKEN_MESSAGE);
	}

	@Test
	@DisplayName("두 주민이 같은 텔레그램을 동시에 연결해 UK 위반이 나면 다른 계정에 연결됨 안내")
	void uniqueViolationIsChatTaken() {
		given(this.linkService.linkByCode(CODE, CHAT))
			.willThrow(new DataIntegrityViolationException("uk_users_telegram_chat_id"));

		this.handler.handle(message("private", "/start " + CODE));

		then(this.client).should().sendMessage(CHAT, TelegramUpdateHandler.CHAT_TAKEN_MESSAGE);
	}

	@Test
	@DisplayName("코드 없는 /start(봇을 직접 찾아 들어옴): 웹에서 연결하라는 안내만")
	void startWithoutCode() {
		this.handler.handle(message("private", "/start"));

		then(this.linkService).should(never()).linkByCode(anyString(), anyLong());
		then(this.client).should().sendMessage(CHAT, TelegramUpdateHandler.NO_CODE_MESSAGE);
	}

	@Test
	@DisplayName("그룹·채널 메시지, 글자가 없는 메시지, /start가 아닌 글은 무시 (답장도 안 함)")
	void ignored() {
		this.handler.handle(message("group", "/start " + CODE));
		this.handler.handle(message("private", null));
		this.handler.handle(message("private", "안녕하세요"));
		this.handler.handle(message("private", "/started " + CODE));
		this.handler.handle(new TelegramUpdate(2L, null));

		verifyNoInteractions(this.linkService, this.client);
	}

	@Test
	@DisplayName("답장 발송이 실패해도 예외를 밖으로 던지지 않음 (연결은 이미 커밋됨)")
	void replyFailureIsSwallowed() {
		given(this.linkService.linkByCode(CODE, CHAT)).willReturn(TelegramLinkResult.LINKED);
		willThrow(new TelegramApiException(Kind.TRANSIENT, 502, null, "텔레그램 sendMessage 실패 (502)")).given(this.client)
			.sendMessage(anyLong(), anyString());

		assertThatCode(() -> this.handler.handle(message("private", "/start " + CODE))).doesNotThrowAnyException();
	}

}
