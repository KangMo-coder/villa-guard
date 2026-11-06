package com.villaguard.camera;

import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WebSecurityTestSupport;
import com.villaguard.user.Building;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * GET /api/cameras/{camera_id}/config 응답 형식 (contracts 3.4). 시드로 응답하는지는 CameraConfigServiceDbTest.
 */
class CameraConfigControllerTest extends WebSecurityTestSupport {

	/** application-test.yml의 app.worker.api-key */
	private static final String WORKER_KEY = "test-only-worker-key-0123456789abcdefghij";

	private static BigDecimal d(String value) {
		return new BigDecimal(value);
	}

	@Test
	@DisplayName("contracts 3.4 형식: 좌표는 끝의 0 없이, 공용 영역의 도어락 위치는 없으면 null, updated_at은 +09:00")
	void config() throws Exception {
		Camera camera = new Camera("cam-01", new Building("샘플빌라"), "201호 앞", 1920, 1080);
		ReflectionTestUtils.setField(camera, "configUpdatedAt", LocalDateTime.of(2026, 11, 1, 10, 0, 0));
		Zone door = new Zone("zone-201-door", camera, "201호 현관", ZoneType.PRIVATE,
				new NormalizedRect(d("0.4200"), d("0.1800"), d("0.2000"), d("0.5500")),
				new DoorLockPoint(d("0.5500"), d("0.4700")));
		Zone wall = new Zone("zone-common-wall", camera, "담장", ZoneType.COMMON,
				new NormalizedRect(d("0.0000"), d("0.0000"), d("1.0000"), d("0.3000")), null);
		given(this.cameraConfigService.getConfig("cam-01")).willReturn(CameraConfigResponse.of(camera, List.of(door, wall)));

		this.mockMvc.perform(get("/api/cameras/cam-01/config").header(WorkerApiKeyFilter.HEADER, WORKER_KEY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.camera_id").value("cam-01"))
			.andExpect(jsonPath("$.width").value(1920))
			.andExpect(jsonPath("$.height").value(1080))
			.andExpect(jsonPath("$.updated_at").value("2026-11-01T10:00:00+09:00"))
			.andExpect(jsonPath("$.zones", hasSize(2)))
			.andExpect(jsonPath("$.zones[0].zone_id").value("zone-201-door"))
			.andExpect(jsonPath("$.zones[0].type").value("PRIVATE"))
			.andExpect(jsonPath("$.zones[0].rect.x").value(0.42))
			.andExpect(jsonPath("$.zones[0].rect.width").value(0.2))
			.andExpect(jsonPath("$.zones[0].door_lock_point.x").value(0.55))
			.andExpect(jsonPath("$.zones[1].rect.x").value(0))
			.andExpect(jsonPath("$.zones[1].rect.width").value(1))
			.andExpect(jsonPath("$.zones[1]").value(hasKey("door_lock_point")))
			.andExpect(jsonPath("$.zones[1].door_lock_point").value(nullValue()))
			// 세대 매핑·화면용 이름은 내보내지 않음 (D-05)
			.andExpect(jsonPath("$.zones[0]").value(not(hasKey("units"))))
			.andExpect(jsonPath("$.zones[0]").value(not(hasKey("name"))))
			// 좌표가 0.4200처럼 나가지 않음
			.andExpect(content().string(not(org.hamcrest.Matchers.containsString("0.4200"))));
	}

	@Test
	@DisplayName("없는 카메라는 404")
	void notFound() throws Exception {
		given(this.cameraConfigService.getConfig("cam-99")).willThrow(new ApiException(ErrorCode.NOT_FOUND));

		this.mockMvc.perform(get("/api/cameras/cam-99/config").header(WorkerApiKeyFilter.HEADER, WORKER_KEY))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	@DisplayName("운영자 JWT로는 호출할 수 없다 (워커 전용, 401)")
	void operatorTokenRejected() throws Exception {
		this.mockMvc
			.perform(get("/api/cameras/cam-01/config").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isUnauthorized());
	}

}
