package com.villaguard.clip;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 클립 보관 기간 설정 (app.clip.retention.*, D-11, BE-19).
 * 주기 작업을 켜고 끄는 값(app.clip.retention.enabled, 환경 변수 CLIP_RETENTION_ENABLED)은
 * {@link ClipRetentionJob}의 @ConditionalOnProperty가 직접 읽어서 여기에는 두지 않는다.
 *
 * @param period 보관 기간. 클립 업로드 시각(clip_uploaded_at)부터 센다. 기본 30일(architecture 95줄 "30일, 잠정")
 * @param batchSize 한 번 돌 때 지우는 최대 건수. 남은 것은 다음 실행(1시간 뒤)에 지운다
 */
@ConfigurationProperties("app.clip.retention")
public record ClipRetentionProperties(Duration period, Integer batchSize) {

	static final Duration DEFAULT_PERIOD = Duration.ofDays(30);

	static final int DEFAULT_BATCH_SIZE = 100;

	public ClipRetentionProperties {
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

}
