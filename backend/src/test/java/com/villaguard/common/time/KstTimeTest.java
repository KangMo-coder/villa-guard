package com.villaguard.common.time;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.TimeZone;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 시각 변환 규칙 (contracts 1.2: ISO 8601 한국 시간 초 단위)
 */
class KstTimeTest {

	@Test
	@DisplayName("useAsJvmDefault: JVM 기본 시간대가 Asia/Seoul이 된다 (main에서 호출)")
	void jvmDefaultTimeZone() {
		TimeZone original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

			KstTime.useAsJvmDefault();

			assertThat(TimeZone.getDefault().getID()).isEqualTo("Asia/Seoul");
		}
		finally {
			TimeZone.setDefault(original);
		}
	}

	@Test
	@DisplayName("toApi: DB 시각(KST)에 +09:00을 붙이고 초 단위로 자른다")
	void toApi() {
		OffsetDateTime api = KstTime.toApi(LocalDateTime.of(2026, 11, 2, 22, 14, 5, 123_000_000));

		assertThat(api).isEqualTo(OffsetDateTime.of(2026, 11, 2, 22, 14, 5, 0, ZoneOffset.ofHours(9)));
		assertThat(KstTime.toApi(null)).isNull();
	}

	@Test
	@DisplayName("fromApi: 다른 오프셋으로 와도 같은 순간의 한국 시간으로 바꾼다")
	void fromApi() {
		LocalDateTime fromKst = KstTime.fromApi(OffsetDateTime.parse("2026-11-02T22:14:05+09:00"));
		LocalDateTime fromUtc = KstTime.fromApi(OffsetDateTime.parse("2026-11-02T13:14:05.999Z"));

		assertThat(fromKst).isEqualTo(LocalDateTime.of(2026, 11, 2, 22, 14, 5));
		assertThat(fromUtc).isEqualTo(LocalDateTime.of(2026, 11, 2, 22, 14, 5));
		assertThat(KstTime.fromApi(null)).isNull();
	}

	@Test
	@DisplayName("now: 초 단위 한국 시간")
	void now() {
		assertThat(KstTime.now().getNano()).isZero();
	}

}
