package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import com.villaguard.clip.ClipProperties.Local;
import com.villaguard.clip.ClipProperties.S3;
import com.villaguard.clip.ClipProperties.StorageType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 클립 저장소 설정 확인. 고른 저장소에 필요한 값이 없으면 기동하지 않는다.
 */
class ClipPropertiesTest {

	private static final String SECRET = "test-only-clip-url-secret-0123456789abcdef";

	private static final Local LOCAL = new Local("data", SECRET, "http://localhost:8080");

	@Test
	@DisplayName("재생 URL 유효시간 기본값은 10분")
	void defaultTtl() {
		assertThat(new ClipProperties(StorageType.LOCAL, null, LOCAL, null).urlTtl()).isEqualTo(Duration.ofMinutes(10));
	}

	@Test
	@DisplayName("local: 폴더·주소·32자 이상 서명 키가 있으면 통과. S3 값은 없어도 됨")
	void local() {
		assertThatCode(() -> new ClipProperties(StorageType.LOCAL, null, LOCAL, null).validate())
			.doesNotThrowAnyException();
		assertThatThrownBy(() -> new ClipProperties(StorageType.LOCAL, null,
				new Local("data", "short", "http://localhost:8080"), null)
			.validate()).isInstanceOf(IllegalStateException.class).hasMessageContaining("CLIP_URL_SECRET");
		assertThatThrownBy(() -> new ClipProperties(StorageType.LOCAL, null, null, null).validate())
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("s3: 버킷이 있으면 통과(리전은 비워도 됨). 로컬 값은 없어도 됨")
	void s3() {
		assertThatCode(() -> new ClipProperties(StorageType.S3, null, null, new S3("bucket", "")).validate())
			.doesNotThrowAnyException();
		assertThatThrownBy(() -> new ClipProperties(StorageType.S3, null, null, new S3("", null)).validate())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("CLIP_S3_BUCKET");
	}

	@Test
	@DisplayName("저장소 종류가 없거나 유효시간이 0 이하면 거절")
	void invalid() {
		assertThatThrownBy(() -> new ClipProperties(null, null, LOCAL, null).validate())
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new ClipProperties(StorageType.LOCAL, Duration.ZERO, LOCAL, null).validate())
			.isInstanceOf(IllegalStateException.class);
	}

}
