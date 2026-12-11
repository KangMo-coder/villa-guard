package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Bot API HTTP 클라이언트 설정.
 * HTTP/2는 요청 하나가 시간 초과로 취소돼도 그 스트림만 끊고 TCP 연결은 풀에 남긴다. 연결이 응답 없이 끊기면
 * 다음 요청도 같은 연결로 들어가 재시작 전까지 복구되지 않으므로 HTTP/1.1로 고정한다(취소하면 연결을 닫음).
 */
class TelegramConfigTest {

	@Test
	@DisplayName("텔레그램 HTTP 클라이언트는 HTTP/1.1로 고정하고 연결 시간 제한은 5초")
	void http11() {
		try (HttpClient client = TelegramConfig.httpClient()) {
			assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
			assertThat(client.connectTimeout()).contains(Duration.ofSeconds(5));
		}
	}

	@Test
	@DisplayName("발송 시간 제한(10초)은 polling 읽기 시간 제한(35초)과 따로이고, polling 읽기 시간 제한은 long polling 대기(25초)보다 길다")
	void timeouts() {
		assertThat(TelegramConfig.SEND_TIMEOUT).isEqualTo(Duration.ofSeconds(10));
		assertThat(TelegramConfig.POLL_READ_TIMEOUT).isEqualTo(Duration.ofSeconds(35));
		assertThat(TelegramConfig.POLL_READ_TIMEOUT)
			.isGreaterThan(Duration.ofSeconds(TelegramPoller.POLL_TIMEOUT_SECONDS));
	}

}
