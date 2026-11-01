package com.villaguard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 워커 인증 설정 (app.worker.*, contracts 1.1).
 *
 * @param apiKey X-Worker-Key 헤더 값. 배포에서는 환경 변수 WORKER_API_KEY. 32자 이상
 */
@ConfigurationProperties("app.worker")
public record WorkerProperties(String apiKey) {

	private static final int MIN_KEY_LENGTH = 32;

	public WorkerProperties {
		if (apiKey == null || apiKey.length() < MIN_KEY_LENGTH) {
			throw new IllegalStateException("app.worker.api-key(WORKER_API_KEY)는 32자 이상이어야 합니다");
		}
	}

}
