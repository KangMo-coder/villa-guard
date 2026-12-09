package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import com.villaguard.clip.ClipRetentionProperties.Mode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** 클립 보관 기간 설정의 기본값·확인·모드 값 읽기 (BE-19) */
class ClipRetentionPropertiesTest {

	/** application.yml의 app.clip.retention.mode 값을 Spring이 읽는 방식 그대로 읽는다 */
	private static ClipRetentionProperties bindMode(String mode) {
		Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("app.clip.retention.mode", mode)));
		return binder.bindOrCreate("app.clip.retention", ClipRetentionProperties.class);
	}

	@Test
	@DisplayName("값이 없으면 꺼짐(off)·30일·100건 — S3 삭제는 되돌릴 수 없어서 기본은 끔")
	void defaults() {
		ClipRetentionProperties properties = new ClipRetentionProperties(null, null, null);

		assertThat(properties.mode()).isEqualTo(Mode.OFF);
		assertThat(properties.period()).isEqualTo(Duration.ofDays(30));
		assertThat(properties.batchSize()).isEqualTo(100);
		assertThatCode(properties::validate).doesNotThrowAnyException();
	}

	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource({ "off, OFF", "dry-run, DRY_RUN", "delete, DELETE", "DELETE, DELETE", "dry_run, DRY_RUN" })
	@DisplayName("환경 변수 값(off·dry-run·delete)을 모드로 읽는다")
	void bindsMode(String value, Mode expected) {
		assertThat(bindMode(value).mode()).isEqualTo(expected);
	}

	@Test
	@DisplayName("값이 비어 있으면(CLIP_RETENTION_MODE=) 꺼짐으로 읽는다")
	void emptyModeIsOff() {
		assertThat(bindMode("").mode()).isEqualTo(Mode.OFF);
	}

	@Test
	@DisplayName("yml에 따옴표 없이 off를 써서 false로 읽혀도 꺼짐 (Spring 바인딩의 false → off 별칭)")
	void yamlFalseIsOff() {
		assertThat(bindMode("false").mode()).isEqualTo(Mode.OFF);
	}

	@Test
	@DisplayName("모르는 값이면 기동하지 않는다 (오타로 실제 삭제가 켜지거나 꺼진 줄 모르는 일 방지)")
	void unknownModeFails() {
		assertThatThrownBy(() -> bindMode("remove")).isInstanceOf(BindException.class);
		assertThatThrownBy(() -> bindMode("dryrun-delete")).isInstanceOf(BindException.class);
	}

	@Test
	@DisplayName("보관 기간이 0 이하면 기동하지 않는다")
	void periodMustBePositive() {
		assertThatThrownBy(() -> new ClipRetentionProperties(null, Duration.ZERO, null).validate())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("app.clip.retention.period");
		assertThatThrownBy(() -> new ClipRetentionProperties(null, Duration.ofDays(-1), null).validate())
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("건수가 1보다 작으면 기동하지 않는다")
	void batchSizeMustBePositive() {
		assertThatThrownBy(() -> new ClipRetentionProperties(null, null, 0).validate())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("app.clip.retention.batch-size");
	}

}
