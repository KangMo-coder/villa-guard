package com.villaguard.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 텔레그램 설정 (app.telegram.*). 토큰·봇 이름 중 하나라도 없으면 텔레그램 꺼짐.
 */
class TelegramPropertiesTest {

	private static final String TOKEN = "123456:test-only-token-abcdefghij";

	@Test
	@DisplayName("토큰과 봇 이름이 모두 있으면 켜짐")
	void enabledWithTokenAndUsername() {
		TelegramProperties props = new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, "http://localhost:5173",
				null);

		assertThat(props.enabled()).isTrue();
	}

	@Test
	@DisplayName("토큰이나 봇 이름 중 하나라도 비어 있으면 꺼짐")
	void disabledWhenTokenOrUsernameMissing() {
		assertThat(new TelegramProperties(null, null, null, null, null).enabled()).isFalse();
		assertThat(new TelegramProperties("", "villa_guard_dev_bot", null, null, null).enabled()).isFalse();
		assertThat(new TelegramProperties("  ", "villa_guard_dev_bot", null, null, null).enabled()).isFalse();
		assertThat(new TelegramProperties(TOKEN, "", null, null, null).enabled()).isFalse();
		assertThat(new TelegramProperties(TOKEN, null, null, null, null).enabled()).isFalse();
	}

	@Test
	@DisplayName("꺼져 있으면 FRONT_URL이 없어도 만들어진다 (다른 팀원 로컬·테스트)")
	void disabledNeedsNoFrontUrl() {
		TelegramProperties props = new TelegramProperties(null, null, null, null, null);

		assertThat(props.enabled()).isFalse();
		assertThat(props.frontUrl()).isNull();
	}

	@Test
	@DisplayName("켜져 있는데 FRONT_URL이 없으면 기동 실패 (알림 링크를 만들 수 없음)")
	void enabledNeedsFrontUrl() {
		assertThatThrownBy(() -> new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, " ", null))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("FRONT_URL")
			.hasMessageNotContaining(TOKEN);
	}

	@Test
	@DisplayName("FRONT_URL 끝의 /는 뺀다 ({FRONT_URL}/events/{event_id}가 //가 되지 않게)")
	void frontUrlTrailingSlash() {
		TelegramProperties props = new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, "http://10.0.0.5:5173/",
				null);

		assertThat(props.frontUrl()).isEqualTo("http://10.0.0.5:5173");
	}

	@Test
	@DisplayName("Bot API 주소 기본값은 https://api.telegram.org")
	void defaultApiBaseUrl() {
		assertThat(new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, "http://x", null).apiBaseUrl())
			.isEqualTo("https://api.telegram.org");
		assertThat(new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, "http://x", "http://mock/").apiBaseUrl())
			.isEqualTo("http://mock");
	}

	@Test
	@DisplayName("toString에 토큰·운영자 chat_id가 나오지 않는다 (로그 노출 방지)")
	void toStringHidesSecrets() {
		TelegramProperties props = new TelegramProperties(TOKEN, "villa_guard_dev_bot", 987654321L,
				"http://localhost:5173", null);

		assertThat(props.toString()).doesNotContain(TOKEN)
			.doesNotContain("987654321")
			.contains("villa_guard_dev_bot");
	}

}
