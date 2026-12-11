package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.clip.ClipRetentionProperties.Mode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 클립 30일 삭제 주기 작업이 모드(off·dry-run·delete)에 따라 갈리는지 (BE-19, 12/8 원모님 요청) */
@ExtendWith(OutputCaptureExtension.class)
class ClipRetentionJobTest {

	private ClipRetentionService service;

	@BeforeEach
	void setUp() {
		this.service = mock(ClipRetentionService.class);
	}

	private ClipRetentionJob job(Mode mode) {
		return new ClipRetentionJob(this.service, new ClipRetentionProperties(mode, null, null));
	}

	@Test
	@DisplayName("off(기본): 아무것도 하지 않는다 (DB 조회도 없음)")
	void offDoesNothing(CapturedOutput output) {
		job(null).run();

		verifyNoInteractions(this.service);
		assertThat(output).contains("클립 보관 만료 정리 모드: OFF");
	}

	@Test
	@DisplayName("dry-run: 대상만 세서 로그로 남기고 지우지 않는다 (0건이어도 남김)")
	void dryRunOnlyPreviews(CapturedOutput output) {
		given(this.service.previewExpired()).willReturn(
				new ClipRetentionService.Preview(3, 1, LocalDateTime.of(2026, 11, 9, 15, 0), List.of("ev-1", "ev-2", "ev-3")));

		job(Mode.DRY_RUN).run();

		verify(this.service).previewExpired();
		verify(this.service, never()).deleteExpired();
		assertThat(output).contains("[확인 모드] 클립 보관 만료 대상 3건 (2026-11-09T15:00 이전 업로드, 판정 대기 신고 1건)")
			.contains("event_id=[ev-1, ev-2, ev-3]")
			.contains("지우지 않음");
	}

	@Test
	@DisplayName("delete: 실제로 지운다")
	void deleteDeletes(CapturedOutput output) {
		given(this.service.deleteExpired()).willReturn(new ClipRetentionService.Result(2, 1, 0));

		job(Mode.DELETE).run();

		verify(this.service).deleteExpired();
		verify(this.service, never()).previewExpired();
		assertThat(output).contains("클립 보관 만료 정리: 삭제 2건, 건너뜀 1건, 실패 0건");
	}

	@Test
	@DisplayName("조회 오류가 나도 작업은 멈추지 않고 예외 종류만 남긴다 (다음 실행에서 다시)")
	void errorIsLoggedOnly(CapturedOutput output) {
		given(this.service.deleteExpired()).willThrow(new IllegalStateException("jdbc:mysql://secret-host/db"));

		job(Mode.DELETE).run();

		assertThat(output).contains("클립 보관 만료 정리 작업 오류 (java.lang.IllegalStateException)")
			.doesNotContain("secret-host");
	}

}
