package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Optional;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.InputStreamSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 클립 업로드 서비스의 실패 처리 (#77 리뷰). 저장 성공 흐름은 ClipUploadDbTest.
 * 저장이 실패하면 500 INTERNAL_ERROR(워커 재시도)이고, 로그에는 이벤트 id와 요약만 남는다.
 */
@ExtendWith(OutputCaptureExtension.class)
class ClipUploadServiceTest {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final LocalDateTime START = LocalDateTime.of(2026, 11, 2, 22, 14, 0);

	private static final LocalDateTime END = LocalDateTime.of(2026, 11, 2, 22, 14, 53);

	private EventRepository eventRepository;

	private ClipStorage storage;

	private ClipUploadService service;

	private final MockMultipartFile file = new MockMultipartFile("file", "clip.mp4", "video/mp4",
			ClipTestFiles.mp4(100));

	@BeforeEach
	void setUp() {
		this.eventRepository = mock(EventRepository.class);
		this.storage = mock(ClipStorage.class);
		this.service = new ClipUploadService(this.eventRepository, this.storage, mock(PlatformTransactionManager.class));
		given(this.eventRepository.existsById(EVENT_ID)).willReturn(true);
	}

	private static void assertError(Runnable call, ErrorCode code) {
		assertThatThrownBy(call::run).isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(code);
	}

	@Test
	@DisplayName("없는 이벤트는 404이고 저장소를 부르지 않는다")
	void unknownEvent() throws IOException {
		given(this.eventRepository.existsById(EVENT_ID)).willReturn(false);

		assertError(() -> this.service.upload(EVENT_ID, this.file, START, END), ErrorCode.NOT_FOUND);
		verify(this.storage, never()).store(anyString(), any(InputStreamSource.class), anyLong());
	}

	@Test
	@DisplayName("S3 저장 실패: 500, DB는 갱신하지 않고 로그에는 event_id와 요약만")
	void storageFailure(CapturedOutput output) throws IOException {
		willThrow(new ClipStorageException("S3 PutObject 실패 (HTTP 403, AccessDenied)")).given(this.storage)
			.store(anyString(), any(InputStreamSource.class), anyLong());

		assertError(() -> this.service.upload(EVENT_ID, this.file, START, END), ErrorCode.INTERNAL_ERROR);
		verify(this.eventRepository, never()).findByIdForUpdate(any());
		assertThat(output).contains("클립 저장 실패 event_id=" + EVENT_ID + " (S3 PutObject 실패 (HTTP 403, AccessDenied))");
	}

	@Test
	@DisplayName("그 밖의 예외는 메시지 없이 예외 종류만 로그에 남긴다 (메시지에 ARN 등이 있어도 남지 않음)")
	void unexpectedFailure(CapturedOutput output) throws IOException {
		willThrow(new IllegalStateException("arn:aws:iam::123456789012:role/villa-guard-ec2")).given(this.storage)
			.store(anyString(), any(InputStreamSource.class), anyLong());

		assertError(() -> this.service.upload(EVENT_ID, this.file, START, END), ErrorCode.INTERNAL_ERROR);
		assertThat(output).contains("(java.lang.IllegalStateException)").doesNotContain("arn:aws");
	}

	@Test
	@DisplayName("저장 성공: 같은 키로 저장하고 이벤트에 기록한다")
	void success() throws IOException {
		Event event = new Event(EVENT_ID, null, null, null, null, START.plusSeconds(5), null, "m", null);
		given(this.eventRepository.findByIdForUpdate(EVENT_ID)).willReturn(Optional.of(event));

		this.service.upload(EVENT_ID, this.file, START, END);

		verify(this.storage).store(ClipStorage.clipKey(EVENT_ID), this.file, 100L);
		assertThat(event.getClipKey()).isEqualTo(ClipStorage.clipKey(EVENT_ID));
		assertThat(event.getClipSizeBytes()).isEqualTo(100);
	}

}
