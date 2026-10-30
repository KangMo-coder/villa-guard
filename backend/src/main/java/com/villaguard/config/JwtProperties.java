package com.villaguard.config;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * JWT 설정 (app.jwt.*, D-09).
 *
 * @param secret HS256 서명 키. 배포에서는 환경 변수 JWT_SECRET. 32바이트 이상
 * @param expiresIn access token 유효기간. 기본 7일, refresh token 없음
 */
@ConfigurationProperties("app.jwt")
public record JwtProperties(String secret, @DefaultValue("7d") Duration expiresIn) {

	/** HS256은 256비트(32바이트) 이상의 키가 필요하다 */
	private static final int MIN_SECRET_BYTES = 32;

	public JwtProperties {
		if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
			throw new IllegalStateException("app.jwt.secret(JWT_SECRET)은 32바이트 이상이어야 합니다");
		}
	}

}
