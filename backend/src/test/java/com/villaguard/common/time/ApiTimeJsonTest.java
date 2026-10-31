package com.villaguard.common.time;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;

/**
 * API 시각이 실제 JSON에서 contracts 1.2 형식(ISO 8601, +09:00, 초 단위)으로 나가고 들어오는지 확인.
 * 앱과 같은 Jackson 설정(Spring Boot가 만든 JsonMapper, application.yml의 spring.jackson.*)을 쓴다.
 * Jackson 기본 동작을 추측하지 않고 여기서 고정해 둔다 (spring.jackson.time-zone 등을 바꾸면 이 테스트가 잡는다).
 */
class ApiTimeJsonTest extends WebSecurityTestSupport {

	/** 응답·요청 DTO 예시: 시각 필드는 OffsetDateTime */
	record Sample(OffsetDateTime detectedAt, OffsetDateTime endedAt) {
	}

	@Autowired
	private JsonMapper jsonMapper;

	@Test
	@DisplayName("응답: KstTime.toApi로 바꾼 시각은 +09:00·초 단위로 나가고, null도 필드가 남는다")
	void serialize() {
		Sample sample = new Sample(KstTime.toApi(LocalDateTime.of(2026, 11, 2, 22, 14, 5, 500_000_000)), null);

		String json = this.jsonMapper.writeValueAsString(sample);

		assertThat(json).isEqualTo("{\"detected_at\":\"2026-11-02T22:14:05+09:00\",\"ended_at\":null}");
	}

	@Test
	@DisplayName("요청: +09:00이나 Z로 받은 시각을 KstTime.fromApi로 바꾸면 같은 한국 시간이 된다")
	void deserialize() {
		Sample kst = this.jsonMapper.readValue("{\"detected_at\":\"2026-11-02T22:14:05+09:00\"}", Sample.class);
		Sample utc = this.jsonMapper.readValue("{\"detected_at\":\"2026-11-02T13:14:05Z\"}", Sample.class);

		LocalDateTime expected = LocalDateTime.of(2026, 11, 2, 22, 14, 5);
		assertThat(KstTime.fromApi(kst.detectedAt())).isEqualTo(expected);
		assertThat(KstTime.fromApi(utc.detectedAt())).isEqualTo(expected);
	}

}
