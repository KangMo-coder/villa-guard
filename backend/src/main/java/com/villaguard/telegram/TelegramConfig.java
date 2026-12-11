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
 * <ul>
 * <li>HTTP/1.1로 고정한다. HTTP/2는 시간 초과로 요청을 취소해도 그 스트림만 끊고 TCP 연결은 풀에 남겨서, 연결이 응답 없이
 * 끊기면 다음 요청도 같은 연결로 들어가 재시작 전까지 복구되지 않는다. HTTP/1.1은 취소하면 연결을 닫고 다음 요청이 새 연결을 연다</li>
 * <li>발송과 polling은 HttpClient(연결 풀)와 시간 제한을 따로 쓴다. 한쪽 연결이 막혀도 다른 쪽에 번지지 않게 하고,
 * 발송은 long polling만큼 오래 기다리지 않게 한다</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TelegramProperties.class)
public class TelegramConfig {

	private static final Logger log = LoggerFactory.getLogger(TelegramConfig.class);

	/** 연결 시간 제한 */
	static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	/** 발송(sendMessage) 요청 시간 제한 */
	static final Duration SEND_TIMEOUT = Duration.ofSeconds(10);

	/** polling(getUpdates) 요청 시간 제한. long polling 대기(TelegramPoller.POLL_TIMEOUT_SECONDS 25초)보다 길어야 한다 */
	static final Duration POLL_READ_TIMEOUT = Duration.ofSeconds(35);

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
		log.info("텔레그램 HTTP 클라이언트 (HTTP/1.1, 연결 {}초, 발송 {}초, polling {}초)", CONNECT_TIMEOUT.toSeconds(),
				SEND_TIMEOUT.toSeconds(), POLL_READ_TIMEOUT.toSeconds());
		return create(properties, SEND_TIMEOUT, POLL_READ_TIMEOUT);
	}

	/**
	 * 발송용과 polling용 HttpClient를 따로 만들어 클라이언트를 만든다 (테스트에서는 시간 제한을 짧게 준다).
	 */
	static TelegramClient create(TelegramProperties properties, Duration sendTimeout, Duration pollReadTimeout) {
		return new TelegramClient(restClient(sendTimeout), restClient(pollReadTimeout), properties);
	}

	/** HTTP/1.1 고정, 연결 시간 제한 5초 */
	static HttpClient httpClient() {
		return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT).build();
	}

	private static RestClient.Builder restClient(Duration timeout) {
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient());
		requestFactory.setReadTimeout(timeout);
		return RestClient.builder().requestFactory(requestFactory);
	}

}
