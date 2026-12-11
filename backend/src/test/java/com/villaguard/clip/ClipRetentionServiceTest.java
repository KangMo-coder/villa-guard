package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.ReportStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 클립 30일 삭제 서비스의 판단과 실패 처리 (BE-19). 실제 DB·저장소까지 통과하는 흐름은 ClipRetentionDbTest.
 */
@ExtendWith(OutputCaptureExtension.class)
class ClipRetentionServiceTest {

	/** 지금 (밀리초는 잘려야 함) */
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 31, 4, 0, 0, 700_000_000);

	private static final LocalDateTime NOW_SECONDS = NOW.withNano(0);

	/** 지금 − 30일 */
	private static final LocalDateTime CUTOFF = NOW_SECONDS.minusDays(30);

	private static final String ID_1 = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a11";

	private static final String ID_2 = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a12";

	private EventRepository eventRepository;

	private FpReportRepository fpReportRepository;

	private ClipStorage storage;

	private ClipRetentionService service;

	@BeforeEach
	void setUp() {
		this.eventRepository = mock(EventRepository.class);
		this.fpReportRepository = mock(FpReportRepository.class);
		this.storage = mock(ClipStorage.class);
		Clock clock = Clock.fixed(NOW.atZone(KstTime.ZONE).toInstant(), KstTime.ZONE);
		this.service = new ClipRetentionService(this.eventRepository, this.fpReportRepository, this.storage,
				new ClipRetentionProperties(null, null, null), clock, mock(PlatformTransactionManager.class));
	}

	/** 클립을 uploadedAt에 올린 이벤트 */
	private static Event eventWithClip(String id, LocalDateTime uploadedAt) {
		Event event = new Event(id, null, null, null, null, uploadedAt.minusMinutes(1), null, "m", null);
		event.attachClip(ClipStorage.clipKey(id), uploadedAt.minusMinutes(1), uploadedAt, 1024, uploadedAt);
		return event;
	}

	private void givenTargets(Event... events) {
		given(this.eventRepository.findClipRetentionTargetIds(any(), any()))
			.willReturn(List.of(events).stream().map(Event::getId).toList());
		for (Event event : events) {
			given(this.eventRepository.findByIdForUpdate(event.getId())).willReturn(Optional.of(event));
		}
	}

	@Test
	@DisplayName("대상 조회: 지금(초 단위) − 30일 이전 업로드를 최대 100개")
	void queryCutoffAndLimit() {
		given(this.eventRepository.findClipRetentionTargetIds(any(), any())).willReturn(List.of());

		ClipRetentionService.Result result = this.service.deleteExpired();

		verify(this.eventRepository).findClipRetentionTargetIds(CUTOFF, PageRequest.of(0, 100));
		assertThat(result.total()).isZero();
	}

	@Test
	@DisplayName("보관 기간이 지난 클립: 저장소 파일을 지우고 clip_deleted_at = 지금 (상태 EXPIRED, clip_key는 남음)")
	void deletesExpiredClip() throws IOException {
		Event event = eventWithClip(ID_1, CUTOFF.minusSeconds(1));
		givenTargets(event);

		ClipRetentionService.Result result = this.service.deleteExpired();

		verify(this.storage).delete("clips/" + ID_1 + ".mp4");
		assertThat(event.getClipDeletedAt()).isEqualTo(NOW_SECONDS);
		assertThat(event.getClipStatus()).isEqualTo(ClipStatus.EXPIRED);
		assertThat(event.getClipKey()).isEqualTo("clips/" + ID_1 + ".mp4");
		assertThat(result).isEqualTo(new ClipRetentionService.Result(1, 0, 0));
	}

	@Test
	@DisplayName("경계: 업로드가 정확히 30일 전이면 지운다")
	void boundaryIsExpired() throws IOException {
		Event event = eventWithClip(ID_1, CUTOFF);
		givenTargets(event);

		assertThat(this.service.deleteExpired().deleted()).isEqualTo(1);
		verify(this.storage).delete(anyString());
	}

	@Test
	@DisplayName("대상을 고른 뒤 다시 올라온 클립(업로드 시각이 새로움)은 지우지 않고 건너뛴다")
	void reuploadedClipIsSkipped() throws IOException {
		Event event = eventWithClip(ID_1, CUTOFF.plusSeconds(1));
		givenTargets(event);

		ClipRetentionService.Result result = this.service.deleteExpired();

		verify(this.storage, never()).delete(anyString());
		assertThat(event.getClipDeletedAt()).isNull();
		assertThat(event.getClipStatus()).isEqualTo(ClipStatus.READY);
		assertThat(result).isEqualTo(new ClipRetentionService.Result(0, 1, 0));
	}

	@Test
	@DisplayName("그사이 이미 지워진 클립·사라진 이벤트는 건너뛴다")
	void alreadyDeletedOrMissingIsSkipped() throws IOException {
		Event event = eventWithClip(ID_1, CUTOFF.minusDays(1));
		event.markClipDeleted(NOW_SECONDS.minusHours(1));
		givenTargets(event);
		given(this.eventRepository.findClipRetentionTargetIds(any(), any())).willReturn(List.of(ID_1, ID_2));
		given(this.eventRepository.findByIdForUpdate(ID_2)).willReturn(Optional.empty());

		ClipRetentionService.Result result = this.service.deleteExpired();

		verify(this.storage, never()).delete(anyString());
		assertThat(event.getClipDeletedAt()).isEqualTo(NOW_SECONDS.minusHours(1));
		assertThat(result).isEqualTo(new ClipRetentionService.Result(0, 2, 0));
	}

	@Test
	@DisplayName("S3 삭제 실패: 그 건은 기록하지 않고(다음 실행에서 다시) 다음 건은 지운다. 로그에는 event_id와 요약만")
	void storageFailureContinues(CapturedOutput output) throws IOException {
		Event failing = eventWithClip(ID_1, CUTOFF.minusDays(2));
		Event next = eventWithClip(ID_2, CUTOFF.minusDays(1));
		givenTargets(failing, next);
		willThrow(new ClipStorageException("DeleteObject 403 AccessDenied")).given(this.storage)
			.delete("clips/" + ID_1 + ".mp4");

		ClipRetentionService.Result result = this.service.deleteExpired();

		assertThat(failing.getClipDeletedAt()).isNull();
		assertThat(failing.getClipStatus()).isEqualTo(ClipStatus.READY);
		assertThat(next.getClipDeletedAt()).isEqualTo(NOW_SECONDS);
		assertThat(result).isEqualTo(new ClipRetentionService.Result(1, 0, 1));
		assertThat(output).contains("클립 보관 만료 삭제 실패 event_id=" + ID_1 + " (DeleteObject 403 AccessDenied)");
	}

	@Test
	@DisplayName("로컬 삭제 실패(IOException): 기록하지 않고, 로그에는 경로 대신 예외 종류만")
	void localIoFailure(CapturedOutput output) throws IOException {
		Event event = eventWithClip(ID_1, CUTOFF.minusDays(1));
		givenTargets(event);
		willThrow(new AccessDeniedException("/secret/path/clips/" + ID_1 + ".mp4")).given(this.storage)
			.delete(anyString());

		ClipRetentionService.Result result = this.service.deleteExpired();

		assertThat(event.getClipDeletedAt()).isNull();
		assertThat(result).isEqualTo(new ClipRetentionService.Result(0, 0, 1));
		assertThat(output).contains("event_id=" + ID_1 + " (java.nio.file.AccessDeniedException)")
			.doesNotContain("/secret/path");
	}

	@Test
	@DisplayName("보관 기간·건수 설정을 그대로 쓴다")
	void customPeriodAndBatchSize() {
		ClipRetentionService custom = new ClipRetentionService(this.eventRepository, this.fpReportRepository, this.storage,
				new ClipRetentionProperties(null, Duration.ofDays(7), 5),
				Clock.fixed(NOW.atZone(KstTime.ZONE).toInstant(), KstTime.ZONE), mock(PlatformTransactionManager.class));
		given(this.eventRepository.findClipRetentionTargetIds(any(), any())).willReturn(List.of());

		custom.deleteExpired();

		verify(this.eventRepository).findClipRetentionTargetIds(NOW_SECONDS.minusDays(7), PageRequest.of(0, 5));
		verify(this.eventRepository, never()).findByIdForUpdate(anyString());
	}

	@Test
	@DisplayName("확인 모드: 대상 건수·판정 대기 신고 건수·앞 10건 id만 돌려주고, 행을 잠그거나 파일을 지우거나 기록하지 않는다")
	void previewDoesNotDelete() throws IOException {
		given(this.eventRepository.countClipRetentionTargets(CUTOFF)).willReturn(250L);
		given(this.fpReportRepository.countOnClipRetentionTargets(ReportStatus.PENDING, CUTOFF)).willReturn(4L);
		given(this.eventRepository.findClipRetentionTargetIds(CUTOFF, PageRequest.of(0, 10)))
			.willReturn(List.of(ID_1, ID_2));

		ClipRetentionService.Preview preview = this.service.previewExpired();

		assertThat(preview.count()).isEqualTo(250L);
		assertThat(preview.pendingReports()).isEqualTo(4L);
		assertThat(preview.cutoff()).isEqualTo(CUTOFF);
		assertThat(preview.sampleIds()).containsExactly(ID_1, ID_2);
		verify(this.eventRepository, never()).findByIdForUpdate(anyString());
		verify(this.storage, never()).delete(anyString());
	}

	@Test
	@DisplayName("확인 모드: 대상이 없으면 신고·id 조회도 하지 않는다")
	void previewEmpty() {
		given(this.eventRepository.countClipRetentionTargets(any())).willReturn(0L);

		ClipRetentionService.Preview preview = this.service.previewExpired();

		assertThat(preview.count()).isZero();
		assertThat(preview.pendingReports()).isZero();
		assertThat(preview.sampleIds()).isEmpty();
		verify(this.eventRepository, never()).findClipRetentionTargetIds(any(), any());
		verify(this.fpReportRepository, never()).countOnClipRetentionTargets(any(), any());
	}

}
