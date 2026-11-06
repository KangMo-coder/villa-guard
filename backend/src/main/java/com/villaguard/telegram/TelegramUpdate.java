package com.villaguard.telegram;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * getUpdates 결과 한 건 (Bot API Update). 계정 연결(/start)에 필요한 칸만 읽는다.
 * message가 아닌 업데이트(수정된 메시지 등)는 message가 null이지만, offset을 넘기려고 update_id는 읽는다.
 *
 * @param updateId 다음 getUpdates의 offset = 마지막 updateId + 1
 * @param message 새 메시지. 없으면 null
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TelegramUpdate(@JsonProperty("update_id") long updateId, @JsonProperty("message") Message message) {

	/**
	 * @param messageId 메시지 id
	 * @param date 보낸 시각 (유닉스 초)
	 * @param chat 대화방. 개인 대화면 chat.id가 그 사용자의 chat_id
	 * @param text 글자 메시지. 사진 등이면 null
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Message(@JsonProperty("message_id") long messageId, @JsonProperty("date") long date,
			@JsonProperty("chat") Chat chat, @JsonProperty("text") String text) {

		/** 글(/start 연결 코드가 들어 있음)은 길이만 보여 준다 */
		@Override
		public String toString() {
			return "Message[messageId=" + this.messageId + ", date=" + this.date + ", chat=" + this.chat + ", text="
					+ ((this.text != null) ? "(가림, " + this.text.length() + "자)" : null) + "]";
		}

	}

	/**
	 * @param id chat_id (users.telegram_chat_id에 저장하는 값)
	 * @param type private(개인 대화)·group·supergroup·channel
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Chat(@JsonProperty("id") long id, @JsonProperty("type") String type) {

		/** chat_id는 가린다 */
		@Override
		public String toString() {
			return "Chat[id=(가림), type=" + this.type + "]";
		}

	}

}
