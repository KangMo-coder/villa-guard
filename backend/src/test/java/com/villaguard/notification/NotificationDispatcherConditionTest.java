package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Clock;

import com.villaguard.config.TelegramProperties;
import com.villaguard.telegram.TelegramClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 발송 작업자는 텔레그램이 켜져 있고 app.telegram.dispatcher-enabled가 false가 아닐 때만 만든다.
 */
class NotificationDispatcherConditionTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(PropertiesConfig.class, NotificationDispatcher.class)
		.withBean(NotificationSendService.class, () -> mock(NotificationSendService.class))
		.withBean(TelegramClient.class, () -> mock(TelegramClient.class))
		.withBean(Clock.class, Clock::systemDefaultZone);

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties(TelegramProperties.class)
	static class PropertiesConfig {

	}

	@Test
	@DisplayName("토큰이 없으면 만들지 않는다")
	void noToken() {
		this.runner.run((context) -> assertThat(context).doesNotHaveBean(NotificationDispatcher.class));
	}

	@Test
	@DisplayName("토큰·봇 이름이 있으면 만든다")
	void enabled() {
		this.runner
			.withPropertyValues("app.telegram.bot-token=123:abc", "app.telegram.bot-username=villa_guard_test_bot",
					"app.telegram.front-url=http://localhost:5173")
			.run((context) -> assertThat(context).hasSingleBean(NotificationDispatcher.class));
	}

	@Test
	@DisplayName("dispatcher-enabled=false면 텔레그램이 켜져 있어도 만들지 않는다 (테스트)")
	void disabledByProperty() {
		this.runner
			.withPropertyValues("app.telegram.bot-token=123:abc", "app.telegram.bot-username=villa_guard_test_bot",
					"app.telegram.front-url=http://localhost:5173", "app.telegram.dispatcher-enabled=false")
			.run((context) -> assertThat(context).doesNotHaveBean(NotificationDispatcher.class));
	}

}
