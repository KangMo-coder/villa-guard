package com.villaguard.telegram;

/**
 * 봇의 /start {코드} 처리 결과. 봇이 결과마다 다른 안내를 보낸다 (TelegramUpdateHandler).
 */
public enum TelegramLinkResult {

	/** 연결함 */
	LINKED,
	/** 이 채팅이 이미 그 사용자에 연결돼 있음. 같은 메시지를 다시 받은 경우(재시작 후)도 여기 */
	ALREADY_LINKED,
	/** 없는 코드, 만료, 이미 쓴 코드, 무효가 된 코드. 어느 경우인지는 알려 주지 않는다(흐름 C 5번) */
	EXPIRED,
	/** 이 텔레그램 계정이 이미 다른 사용자에 연결돼 있음(uk_users_telegram_chat_id). 코드는 쓰지 않은 채로 둔다 */
	CHAT_TAKEN

}
