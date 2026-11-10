package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 로컬 재생 서비스: 서명 → 이벤트·클립 상태 → 파일 순서로 확인 (openapi streamClip).
 */
class ClipPlaybackServiceTest {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final Instant NOW = Instant.parse("2026-11-07T06:00:00Z");

	@TempDir
	Path dir;

	private LocalClipStorage storage;

	private EventRepository eventRepository;

	private ClipPlaybackService service;

	private long expires;

	private String signature;

	@BeforeEach
	void setUp() {
		this.storage = new LocalClipStorage(this.dir, "test-only-clip-url-secret-0123456789abcdef",
				"http://localhost:8080");
		this.eventRepository = mock(EventRepository.class);
		this.service = new ClipPlaybackService(this.storage, this.eventRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		this.expires = NOW.plusSeconds(600).getEpochSecond();
		this.signature = this.storage.sign(EVENT_ID, this.expires);
	}

	/** 클립이 올라온 이벤트 (카메라·영역은 이 테스트에서 쓰지 않음) */
	private static Event eventWithClip() {
		Event event = new Event(EVENT_ID, null, null, null, null, LocalDateTime.of(2026, 11, 7, 15, 0), null, "m", null);
		event.attachClip(ClipStorage.clipKey(EVENT_ID), LocalDateTime.of(2026, 11, 7, 14, 59, 55),
				LocalDateTime.of(2026, 11, 7, 15, 0, 48), 100, LocalDateTime.of(2026, 11, 7, 15, 1));
		return event;
	}

	private void storeFile() throws IOException {
		byte[] data = ClipTestFiles.mp4(100);
		this.storage.store(ClipStorage.clipKey(EVENT_ID), new ByteArrayResource(data), data.length);
	}

	private static void assertError(Runnable call, ErrorCode code) {
		assertThatThrownBy(call::run).isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(code);
	}

	@Test
	@DisplayName("서명이 맞고 클립이 READY이고 파일이 있으면 파일을 돌려준다")
	void ok() throws IOException {
		storeFile();
		given(this.eventRepository.findById(EVENT_ID)).willReturn(Optional.of(eventWithClip()));

		Resource clip = this.service.open(EVENT_ID, this.expires, this.signature);
		assertThat(clip.contentLength()).isEqualTo(100);
	}

	@Test
	@DisplayName("서명 불일치·만료는 401이고 DB를 보지 않는다 (서명 없이 이벤트 존재 여부를 알 수 없게)")
	void badSignature() {
		assertError(() -> this.service.open(EVENT_ID, this.expires, "forged"), ErrorCode.UNAUTHORIZED);
		long past = NOW.minusSeconds(1).getEpochSecond();
		assertError(() -> this.service.open(EVENT_ID, past, this.storage.sign(EVENT_ID, past)), ErrorCode.UNAUTHORIZED);
		verify(this.eventRepository, never()).findById(any());
	}

	@Test
	@DisplayName("이벤트 없음·클립 준비 중·보관 만료·파일 없음은 404")
	void notFound() throws IOException {
		given(this.eventRepository.findById(EVENT_ID)).willReturn(Optional.empty());
		assertError(() -> this.service.open(EVENT_ID, this.expires, this.signature), ErrorCode.NOT_FOUND);

		Event preparing = new Event(EVENT_ID, null, null, null, null, LocalDateTime.of(2026, 11, 7, 15, 0), null, "m",
				null);
		given(this.eventRepository.findById(EVENT_ID)).willReturn(Optional.of(preparing));
		assertError(() -> this.service.open(EVENT_ID, this.expires, this.signature), ErrorCode.NOT_FOUND);

		// READY인데 파일이 없음
		Event ready = eventWithClip();
		given(this.eventRepository.findById(EVENT_ID)).willReturn(Optional.of(ready));
		assertError(() -> this.service.open(EVENT_ID, this.expires, this.signature), ErrorCode.NOT_FOUND);

		// 보관 만료 (파일이 남아 있어도 열지 않음)
		storeFile();
		ReflectionTestUtils.setField(ready, "clipDeletedAt", LocalDateTime.of(2026, 12, 7, 3, 0));
		assertError(() -> this.service.open(EVENT_ID, this.expires, this.signature), ErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("S3 저장소에서는 이 API를 쓰지 않으므로 404")
	void notLocalStorage() {
		ClipPlaybackService s3Mode = new ClipPlaybackService(mock(ClipStorage.class), this.eventRepository,
				Clock.fixed(NOW, ZoneOffset.UTC));
		assertError(() -> s3Mode.open(EVENT_ID, this.expires, this.signature), ErrorCode.NOT_FOUND);
	}

}
