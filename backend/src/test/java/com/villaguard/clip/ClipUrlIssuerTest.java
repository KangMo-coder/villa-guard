package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import com.villaguard.clip.ClipUrlIssuer.ClipUrl;
import com.villaguard.event.Event;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 재생 URL 발급 (openapi EventDetail clip_url·clip_url_expires_at). READY일 때만 값이 있다.
 */
class ClipUrlIssuerTest {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	/** 밀리초가 붙은 현재 시각 → 만료 시각은 초 단위로 맞춘다 */
	private static final Instant NOW = Instant.parse("2026-11-07T06:00:00.750Z");

	@TempDir
	Path dir;

	private Event event() {
		return new Event(EVENT_ID, null, null, null, null, LocalDateTime.of(2026, 11, 7, 15, 0), null, "m", null);
	}

	@Test
	@DisplayName("READY: 10분 뒤 만료(+09:00, 초 단위), URL의 expires와 같은 시각이고 재생 API에서 서명이 맞는다")
	void ready() {
		LocalClipStorage storage = new LocalClipStorage(this.dir, "test-only-clip-url-secret-0123456789abcdef",
				"http://localhost:8080");
		ClipUrlIssuer issuer = new ClipUrlIssuer(storage, Duration.ofMinutes(10), Clock.fixed(NOW, ZoneOffset.UTC));
		Event event = event();
		event.attachClip(ClipStorage.clipKey(EVENT_ID), null, null, 10, LocalDateTime.of(2026, 11, 7, 15, 1));

		ClipUrl url = issuer.issue(event).orElseThrow();

		assertThat(url.expiresAt()).isEqualTo(OffsetDateTime.parse("2026-11-07T15:10:00+09:00"));
		var query = UriComponentsBuilder.fromUriString(url.url()).build().getQueryParams();
		long expires = Long.parseLong(query.getFirst("expires"));
		assertThat(expires).isEqualTo(url.expiresAt().toEpochSecond());
		assertThat(storage.verify(EVENT_ID, expires, query.getFirst("signature"), NOW)).isTrue();
	}

	@Test
	@DisplayName("PREPARING(업로드 전)·EXPIRED(보관 만료)는 URL 없음")
	void notReady() {
		ClipUrlIssuer issuer = new ClipUrlIssuer(
				new LocalClipStorage(this.dir, "test-only-clip-url-secret-0123456789abcdef", "http://localhost:8080"),
				Duration.ofMinutes(10), Clock.fixed(NOW, ZoneOffset.UTC));
		Event event = event();
		assertThat(issuer.issue(event)).isEmpty();

		event.attachClip(ClipStorage.clipKey(EVENT_ID), null, null, 10, LocalDateTime.of(2026, 11, 7, 15, 1));
		ReflectionTestUtils.setField(event, "clipDeletedAt", LocalDateTime.of(2026, 12, 7, 3, 0));
		assertThat(issuer.issue(event)).isEmpty();
	}

}
