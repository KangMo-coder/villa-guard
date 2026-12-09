package com.villaguard.clip;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 설정(app.clip.storage)에 따라 클립 저장소를 하나 만든다 (BE-9).
 * 로컬 프로필은 local, 배포(프로필 없음)는 s3가 기본값이다 (application*.yml).
 * S3 클라이언트는 AutoCloseable이라 앱이 꺼질 때 Spring이 close()를 부른다.
 * 보관 기간 설정(ClipRetentionProperties, BE-19)도 여기서 등록한다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ ClipProperties.class, ClipRetentionProperties.class })
class ClipStorageConfig {

	@Bean
	ClipStorage clipStorage(ClipProperties properties, Clock clock) {
		properties.validate();
		return switch (properties.storage()) {
			case LOCAL -> new LocalClipStorage(properties.local().dirPath(), properties.local().signingSecret(),
					properties.local().publicBaseUrl());
			case S3 -> S3ClipStorage.create(properties.s3(), clock);
		};
	}

}
