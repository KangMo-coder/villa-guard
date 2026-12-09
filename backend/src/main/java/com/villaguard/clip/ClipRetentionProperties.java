package com.villaguard.clip;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 클립 보관 기간 설정 (app.clip.retention.*, D-11, BE-19).
 * <p>
 * S3에서 지운 클립은 되돌릴 수 없어서 기본은 꺼짐(OFF)이다. 켤 때는 확인 모드(DRY_RUN)로 대상을 먼저 보고
 * 실제 삭제(DELETE)로 바꾼다 (12/8 원모님 요청).
 *
 * @param mode 작업 모드. 환경 변수 CLIP_RETENTION_MODE = off(기본) · dry-run · delete. 값이 비어 있으면 off, 다른 값이면 기동하지 않는다
 * @param period 보관 기간. 클립 업로드 시각(clip_uploaded_at)부터 센다. 기본 30일(D-11, architecture 3장 클립 저장소 "30일, 잠정")
 * @param batchSize 한 번 돌 때 지우는 최대 건수. 남은 것은 다음 실행(1시간 뒤)에 지운다
 */
@ConfigurationProperties("app.clip.retention")
public record ClipRetentionProperties(Mode mode, Duration period, Integer batchSize) {

	static final Duration DEFAULT_PERIOD = Duration.ofDays(30);

	static final int DEFAULT_BATCH_SIZE = 100;

	public ClipRetentionProperties {
		if (mode == null) {
			mode = Mode.OFF;
		}
		if (period == null) {
			period = DEFAULT_PERIOD;
		}
		if (batchSize == null) {
			batchSize = DEFAULT_BATCH_SIZE;
		}
	}

	/** 값이 맞는지 확인한다. 틀리면 기동하지 않는다 */
	public void validate() {
		if (this.period.isNegative() || this.period.isZero()) {
			throw new IllegalStateException("app.clip.retention.period는 0보다 커야 합니다");
		}
		if (this.batchSize <= 0) {
			throw new IllegalStateException("app.clip.retention.batch-size는 1 이상이어야 합니다");
		}
	}

	/**
	 * 클립 30일 삭제 작업 모드. 설정 값은 소문자·하이픈으로 써도 된다(dry-run → DRY_RUN, Spring 바인딩 규칙).
	 */
	public enum Mode {

		/** 아무것도 하지 않음 (기본) */
		OFF,

		/** 삭제 대상만 찾아서 로그로 남김. 파일 삭제·clip_deleted_at 기록은 하지 않음 */
		DRY_RUN,

		/** 실제로 파일을 지우고 clip_deleted_at을 기록 */
		DELETE

	}

}
