package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 텔레그램이 꺼져 있으면 polling·발송 빈을 아예 만들지 않는다 (@ConditionalOnTelegramEnabled).
 */
class TelegramEnabledConditionTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(SampleConfig.class);

	@Test
	@DisplayName("설정이 없으면 빈을 만들지 않는다")
	void noProperties() {
		this.runner.run((context) -> assertThat(context).doesNotHaveBean("telegramOnly"));
	}

	@Test
	@DisplayName("토큰만 있거나 봇 이름만 있으면 빈을 만들지 않는다")
	void onlyOne() {
		this.runner.withPropertyValues("app.telegram.bot-token=123:abc")
			.run((context) -> assertThat(context).doesNotHaveBean("telegramOnly"));
		this.runner.withPropertyValues("app.telegram.bot-username=villa_guard_dev_bot")
			.run((context) -> assertThat(context).doesNotHaveBean("telegramOnly"));
	}

	@Test
	@DisplayName("빈 문자열(환경 변수 기본값 ${TELEGRAM_BOT_TOKEN:})이면 빈을 만들지 않는다")
	void blankValues() {
		this.runner.withPropertyValues("app.telegram.bot-token=", "app.telegram.bot-username= ")
			.run((context) -> assertThat(context).doesNotHaveBean("telegramOnly"));
	}

	@Test
	@DisplayName("토큰과 봇 이름이 모두 있으면 빈을 만든다")
	void both() {
		this.runner.withPropertyValues("app.telegram.bot-token=123:abc", "app.telegram.bot-username=villa_guard_dev_bot")
			.run((context) -> assertThat(context).hasBean("telegramOnly"));
	}

	@Configuration(proxyBeanMethods = false)
	static class SampleConfig {

		@Bean
		@ConditionalOnTelegramEnabled
		String telegramOnly() {
			return "on";
		}

	}

}
