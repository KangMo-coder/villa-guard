package com.villaguard.telegram;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * 봇이 받은 메시지 처리 (아키텍처 흐름 C). 개인 대화의 /start {코드}만 연결을 시도한다.
 * <ul>
 * <li>딥링크로 들어오면 텔레그램 앱이 "/start {코드}"를 보낸다. "/start@봇이름 {코드}"도 같이 받는다</li>
 * <li>코드 없는 /start(봇을 직접 찾아 들어옴)에는 웹에서 연결하라고 안내한다</li>
 * <li>그룹·채널, 글자가 없는 메시지, 그 밖의 글은 무시한다(답장 없음)</li>
 * </ul>
 * 연결은 TelegramLinkService에서 커밋하고, 안내 메시지는 커밋한 뒤 보낸다. 안내 발송이 실패해도 연결은 그대로다.
 * 로그에는 chat_id를 남기지 않는다.
 */
@Component
@ConditionalOnTelegramEnabled
public class TelegramUpdateHandler {

	private static final Logger log = LoggerFactory.getLogger(TelegramUpdateHandler.class);

	static final String LINKED_MESSAGE = "텔레그램 알림이 연결됐어요. 이제 침입 의심 알림을 이 채팅으로 보내 드려요. 웹 화면으로 돌아가 주세요.";

	static final String ALREADY_LINKED_MESSAGE = "이미 연결돼 있어요. 알림은 이 채팅으로 보내 드려요.";

	/** 아키텍처 흐름 C 5번 문구 */
	static final String EXPIRED_MESSAGE = "링크가 만료됐어요. 웹에서 다시 연결해 주세요.";

	static final String CHAT_TAKEN_MESSAGE = "이 텔레그램은 다른 계정에 연결돼 있어요. 그 계정에서 해제한 뒤 다시 연결해 주세요.";

	static final String NO_CODE_MESSAGE = "알림을 받으려면 주민 웹의 텔레그램 연결 화면에서 연결 버튼을 눌러 주세요.";

	private static final String PRIVATE_CHAT = "private";

	/** /start, /start {코드}, /start@봇이름 {코드} */
	private static final Pattern START = Pattern.compile("^/start(?:@\\S+)?(?:\\s+(\\S+))?\\s*$");

	private final TelegramLinkService linkService;

	private final TelegramClient client;

	public TelegramUpdateHandler(TelegramLinkService linkService, TelegramClient client) {
		this.linkService = linkService;
		this.client = client;
	}

	public void handle(TelegramUpdate update) {
		TelegramUpdate.Message message = update.message();
		if (message == null || message.chat() == null || !PRIVATE_CHAT.equals(message.chat().type())
				|| message.text() == null) {
			return;
		}
		Matcher start = START.matcher(message.text().strip());
		if (!start.matches()) {
			return;
		}
		long chatId = message.chat().id();
		String code = start.group(1);
		if (code == null) {
			reply(update, chatId, NO_CODE_MESSAGE);
			return;
		}
		reply(update, chatId, messageFor(link(code, chatId)));
	}

	private TelegramLinkResult link(String code, long chatId) {
		try {
			return this.linkService.linkByCode(code, chatId);
		}
		catch (DataIntegrityViolationException e) {
			// 두 주민이 같은 텔레그램을 동시에 연결함 (uk_users_telegram_chat_id)
			return TelegramLinkResult.CHAT_TAKEN;
		}
	}

	private static String messageFor(TelegramLinkResult result) {
		return switch (result) {
			case LINKED -> LINKED_MESSAGE;
			case ALREADY_LINKED -> ALREADY_LINKED_MESSAGE;
			case EXPIRED -> EXPIRED_MESSAGE;
			case CHAT_TAKEN -> CHAT_TAKEN_MESSAGE;
		};
	}

	private void reply(TelegramUpdate update, long chatId, String text) {
		try {
			this.client.sendMessage(chatId, text);
		}
		catch (TelegramApiException e) {
			log.warn("봇 안내 메시지를 보내지 못함 update_id={}: {}", update.updateId(), e.getMessage());
		}
	}

}
