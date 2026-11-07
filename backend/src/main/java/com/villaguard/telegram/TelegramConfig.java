package com.villaguard.telegram;

import java.net.http.HttpClient;
import java.time.Duration;

import com.villaguard.config.TelegramProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 텔레그램 설정과 Bot API 클라이언트. 토큰이나 봇 이름이 없으면 클라이언트를 만들지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TelegramProperties.class)
public class TelegramConfig {

	private static final Logger log = LoggerFactory.getLogger(TelegramConfig.class);

	/** 연결 시간 제한 */
	static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	/** 읽기 시간 제한. long polling 대기(25초)보다 길어야 한다 */
	static final Duration READ_TIMEOUT = Duration.ofSeconds(35);

	public TelegramConfig(TelegramProperties properties) {
		if (properties.enabled()) {
			log.info("텔레그램 켜짐 (봇 {})", properties.botUsername());
		}
		else {
			log.info("텔레그램 토큰이나 봇 이름이 없어 polling·발송을 끕니다");
		}
	}

	@Bean
	@ConditionalOnTelegramEnabled
	TelegramClient telegramClient(TelegramProperties properties) {
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(READ_TIMEOUT);
		return new TelegramClient(RestClient.builder().requestFactory(requestFactory), properties);
	}

}
