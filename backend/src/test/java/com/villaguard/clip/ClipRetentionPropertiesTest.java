package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 클립 보관 기간 설정의 기본값과 확인 (BE-19) */
class ClipRetentionPropertiesTest {

	@Test
	@DisplayName("값이 없으면 30일·100건")
	void defaults() {
		ClipRetentionProperties properties = new ClipRetentionProperties(null, null);

		assertThat(properties.period()).isEqualTo(Duration.ofDays(30));
		assertThat(properties.batchSize()).isEqualTo(100);
		assertThatCode(properties::validate).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("보관 기간이 0 이하면 기동하지 않는다")
	void periodMustBePositive() {
		assertThatThrownBy(() -> new ClipRetentionProperties(Duration.ZERO, null).validate())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("app.clip.retention.period");
		assertThatThrownBy(() -> new ClipRetentionProperties(Duration.ofDays(-1), null).validate())
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("건수가 1보다 작으면 기동하지 않는다")
	void batchSizeMustBePositive() {
		assertThatThrownBy(() -> new ClipRetentionProperties(null, 0).validate())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("app.clip.retention.batch-size");
	}

}
