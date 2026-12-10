package com.villaguard.camera.heartbeat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.operator.ZoneService;
import com.villaguard.operator.ZoneUpdateRequest;
import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.MutableClock;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * POST /api/cameras/{camera_id}/heartbeat 수신 상태 저장 (contracts 3.5, tables.md 3.5).
 * <p>
 * 시드 카메라는 바꾸지 않으려고 이 테스트만 쓰는 카메라({@link #CAMERA}, 시드 건물 1)를 만들고 테스트 전후로 지운다.
 * 시계는 고정({@link MutableClock})이라 수신 시각을 정확한 값으로 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(CameraHeartbeatDbTest.FixedClock.class)
class CameraHeartbeatDbTest extends WorkerApiDbTestSupport {

	static final String CAMERA = "hb-test-cam";

	static final String ZONE = "hb-test-zone";

	/** 소수점 아래가 있는 시각: 수신 시각을 초 단위로 잘라 저장하는지 확인한다 */
	static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 14, 20, 30, 789_000_000);

	static final LocalDateTime NOW_SECONDS = NOW.truncatedTo(ChronoUnit.SECONDS);

	@TestConfiguration
	static class FixedClock {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(NOW);
		}

	}

	@Autowired
	private MutableClock clock;

	@Autowired
	private ZoneService zoneService;

	@BeforeEach
	void setUp() {
		cleanUpTestCamera();
		this.clock.set(NOW);
		this.jdbc.update("INSERT INTO camera (id, building_id, name, width, height) VALUES (?, 1, '수신 상태 테스트', 1920, 1080)",
				CAMERA);
	}

	@AfterEach
	void cleanUpTestCamera() {
		this.jdbc.update("DELETE FROM zone_unit WHERE zone_id LIKE 'hb-test-%'");
		this.jdbc.update("DELETE FROM zone WHERE camera_id LIKE 'hb-test-%'");
		this.jdbc.update("DELETE FROM camera WHERE id LIKE 'hb-test-%'");
	}

	private ResultActions heartbeat(String cameraId, String json) throws Exception {
		return this.mockMvc.perform(post("/api/cameras/{cameraId}/heartbeat", cameraId)
			.header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json));
	}

	private ResultActions heartbeat(String json) throws Exception {
		return heartbeat(CAMERA, json);
	}

	private <T> T column(String column, Class<T> type) {
		return this.jdbc.queryForObject("SELECT " + column + " FROM camera WHERE id = ?", type, CAMERA);
	}

	private static final String RECEIVING = """
			{ "last_frame_at": "2026-12-10T14:20:00+09:00", "fps": 14.8, "worker_version": "0.1.0" }
			""";

	private static final String BEFORE_FIRST_FRAME = """
			{ "last_frame_at": null, "fps": null, "worker_version": "0.1.0" }
			""";

	@Test
	@DisplayName("프레임을 받는 중이면 204, 수신 시각(서버 시각, 초 단위)·마지막 프레임 시각·fps·워커 버전을 저장한다")
	void receiving() throws Exception {
		heartbeat(RECEIVING).andExpect(status().isNoContent()).andExpect(content().string(""));

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isEqualTo(NOW_SECONDS);
		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("last_fps", BigDecimal.class)).isEqualByComparingTo("14.8");
		assertThat(column("worker_version", String.class)).isEqualTo("0.1.0");
		assertThat(column("null_frame_since", LocalDateTime.class)).isNull();
	}

	@Test
	@DisplayName("첫 프레임 전(null)이면 마지막 프레임 시각·fps는 비워 두고, null을 처음 받은 시각을 기록한다")
	void beforeFirstFrame() throws Exception {
		heartbeat(BEFORE_FIRST_FRAME).andExpect(status().isNoContent());

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isEqualTo(NOW_SECONDS);
		assertThat(column("last_frame_at", LocalDateTime.class)).isNull();
		assertThat(column("last_fps", BigDecimal.class)).isNull();
		assertThat(column("null_frame_since", LocalDateTime.class)).isEqualTo(NOW_SECONDS);
	}

	@Test
	@DisplayName("null이 이어지면 null을 처음 받은 시각은 그대로 두고 수신 시각만 바꾼다 (5분 판단 기준)")
	void nullContinues() throws Exception {
		heartbeat(BEFORE_FIRST_FRAME).andExpect(status().isNoContent());
		this.clock.advance(Duration.ofSeconds(60));
		heartbeat(BEFORE_FIRST_FRAME).andExpect(status().isNoContent());

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isEqualTo(NOW_SECONDS.plusSeconds(60));
		assertThat(column("null_frame_since", LocalDateTime.class)).isEqualTo(NOW_SECONDS);
	}

	@Test
	@DisplayName("null 뒤에 프레임이 오면 마지막 프레임 시각을 채우고 null을 처음 받은 시각은 지운다")
	void firstFrameAfterNull() throws Exception {
		heartbeat(BEFORE_FIRST_FRAME).andExpect(status().isNoContent());
		this.clock.advance(Duration.ofSeconds(60));
		heartbeat(RECEIVING).andExpect(status().isNoContent());

		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("null_frame_since", LocalDateTime.class)).isNull();
	}

	@Test
	@DisplayName("프레임을 받은 뒤 워커가 재시작해 null이 오면 마지막 프레임 시각을 유지하고 null 시각은 기록하지 않는다 (contracts 3.5)")
	void nullAfterRestart() throws Exception {
		heartbeat(RECEIVING).andExpect(status().isNoContent());
		this.clock.advance(Duration.ofSeconds(60));
		heartbeat("""
				{ "last_frame_at": null, "fps": null, "worker_version": "0.2.0" }
				""").andExpect(status().isNoContent());

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isEqualTo(NOW_SECONDS.plusSeconds(60));
		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("null_frame_since", LocalDateTime.class)).isNull();
		assertThat(column("last_fps", BigDecimal.class)).isNull();
		assertThat(column("worker_version", String.class)).isEqualTo("0.2.0");
	}

	@Test
	@DisplayName("프레임이 끊기면(fps 0, 마지막 프레임 시각 그대로) 그대로 저장한다")
	void stalled() throws Exception {
		heartbeat(RECEIVING).andExpect(status().isNoContent());
		this.clock.advance(Duration.ofSeconds(60));
		heartbeat("""
				{ "last_frame_at": "2026-12-10T14:20:00+09:00", "fps": 0, "worker_version": "0.1.0" }
				""").andExpect(status().isNoContent());

		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("last_fps", BigDecimal.class)).isEqualByComparingTo("0");
	}

	@Test
	@DisplayName("같은 요청을 다시 보내면 204, 수신 시각만 새 시각으로 바뀐다")
	void retry() throws Exception {
		heartbeat(RECEIVING).andExpect(status().isNoContent());
		this.clock.advance(Duration.ofSeconds(5));
		heartbeat(RECEIVING).andExpect(status().isNoContent());

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isEqualTo(NOW_SECONDS.plusSeconds(5));
		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("last_fps", BigDecimal.class)).isEqualByComparingTo("14.8");
	}

	@Test
	@DisplayName("다른 오프셋으로 온 프레임 시각은 같은 순간의 한국 시간으로, 밀리초는 버리고 저장한다. fps는 소수 둘째 자리로 반올림")
	void otherOffsetAndRounding() throws Exception {
		heartbeat("""
				{ "last_frame_at": "2026-12-10T05:20:00.900Z", "fps": 14.856, "worker_version": "0.1.0" }
				""").andExpect(status().isNoContent());

		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("last_fps", BigDecimal.class)).isEqualByComparingTo("14.86");
	}

	@Test
	@DisplayName("프레임 시각이 서버 시각보다 미래여도, 저장된 값보다 과거여도 받은 값으로 저장한다 (재생·--speed 시연)")
	void futureAndPastFrameTime() throws Exception {
		heartbeat("""
				{ "last_frame_at": "2026-12-10T15:00:00+09:00", "fps": 14.8, "worker_version": "0.1.0" }
				""").andExpect(status().isNoContent());
		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 15, 0, 0));

		heartbeat("""
				{ "last_frame_at": "2026-12-01T09:00:00+09:00", "fps": 14.8, "worker_version": "0.1.0" }
				""").andExpect(status().isNoContent());
		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 1, 9, 0, 0));
	}

	@Test
	@DisplayName("프레임 시각과 fps 중 하나만 null이어도 막지 않고 받은 그대로 저장한다")
	void mismatchedPairIsStoredAsIs() throws Exception {
		heartbeat("""
				{ "last_frame_at": null, "fps": 3.5, "worker_version": "0.1.0" }
				""").andExpect(status().isNoContent());
		assertThat(column("last_frame_at", LocalDateTime.class)).isNull();
		assertThat(column("last_fps", BigDecimal.class)).isEqualByComparingTo("3.5");
		assertThat(column("null_frame_since", LocalDateTime.class)).isEqualTo(NOW_SECONDS);

		heartbeat("""
				{ "last_frame_at": "2026-12-10T14:20:00+09:00", "fps": null, "worker_version": "0.1.0" }
				""").andExpect(status().isNoContent());
		assertThat(column("last_frame_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 14, 20, 0));
		assertThat(column("last_fps", BigDecimal.class)).isNull();
		assertThat(column("null_frame_since", LocalDateTime.class)).isNull();
	}

	@Test
	@DisplayName("수신 상태 컬럼만 바꾸고 장애 상태·설정 시각·이름·스냅샷은 그대로 둔다")
	void otherColumnsUntouched() throws Exception {
		this.jdbc.update("""
				UPDATE camera SET health_status = 'DOWN', down_reason = 'WORKER_SILENT',
				health_changed_at = '2026-12-10 13:00:00', config_updated_at = '2026-12-01 10:00:00',
				snapshot_key = 'snapshots/hb-test-cam.jpg', snapshot_captured_at = '2026-12-10 12:00:00'
				WHERE id = ?
				""", CAMERA);

		heartbeat(RECEIVING).andExpect(status().isNoContent());

		assertThat(column("health_status", String.class)).isEqualTo("DOWN");
		assertThat(column("down_reason", String.class)).isEqualTo("WORKER_SILENT");
		assertThat(column("health_changed_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 10, 13, 0, 0));
		assertThat(column("config_updated_at", LocalDateTime.class)).isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 0, 0));
		assertThat(column("name", String.class)).isEqualTo("수신 상태 테스트");
		assertThat(column("snapshot_key", String.class)).isEqualTo("snapshots/hb-test-cam.jpg");
		assertThat(column("snapshot_captured_at", LocalDateTime.class))
			.isEqualTo(LocalDateTime.of(2026, 12, 10, 12, 0, 0));
	}

	@Test
	@DisplayName("없는 카메라는 404 NOT_FOUND")
	void unknownCamera() throws Exception {
		heartbeat("hb-test-none", RECEIVING).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	@DisplayName("fps가 음수이거나 999.99를 넘으면 400 (errors에 fps), 저장하지 않는다")
	void invalidFps() throws Exception {
		heartbeat("""
				{ "last_frame_at": "2026-12-10T14:20:00+09:00", "fps": -0.1, "worker_version": "0.1.0" }
				""").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("fps"));
		heartbeat("""
				{ "last_frame_at": "2026-12-10T14:20:00+09:00", "fps": 1000, "worker_version": "0.1.0" }
				""").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("fps"));

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isNull();
	}

	@Test
	@DisplayName("워커 버전이 없거나 비었거나 30자를 넘으면 400 (errors에 worker_version)")
	void invalidWorkerVersion() throws Exception {
		heartbeat("""
				{ "last_frame_at": null, "fps": null }
				""").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("worker_version"));
		heartbeat("""
				{ "last_frame_at": null, "fps": null, "worker_version": " " }
				""").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("worker_version"));
		heartbeat("""
				{ "last_frame_at": null, "fps": null, "worker_version": "%s" }
				""".formatted("v".repeat(31))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("worker_version"));

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isNull();
	}

	@Test
	@DisplayName("프레임 시각에 오프셋이 없거나 형식이 틀리면, 본문이 없거나 JSON이 아니면 400 INVALID_REQUEST (contracts 1.2)")
	void invalidBody() throws Exception {
		heartbeat("""
				{ "last_frame_at": "2026-12-10T14:20:00", "fps": 14.8, "worker_version": "0.1.0" }
				""").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		heartbeat("""
				{ "last_frame_at": "2026/12/10 14:20", "fps": 14.8, "worker_version": "0.1.0" }
				""").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		heartbeat("").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		heartbeat("not json").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isNull();
	}

	@Test
	@DisplayName("heartbeat 뒤에 운영자가 영역을 고쳐도 수신 상태 값은 그대로 남는다 (차례로 일어난 경우)")
	void zoneUpdateAfterHeartbeat() throws Exception {
		this.jdbc.update("""
				INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height)
				VALUES (?, ?, '공용 테스트 영역', 'COMMON', 0.1, 0.1, 0.2, 0.2)
				""", ZONE, CAMERA);
		heartbeat(BEFORE_FIRST_FRAME).andExpect(status().isNoContent());

		this.zoneService.update(ZONE, new ZoneUpdateRequest("이름 바꾼 영역", ZoneType.COMMON,
				new RectDto(new BigDecimal("0.1"), new BigDecimal("0.1"), new BigDecimal("0.3"), new BigDecimal("0.3")),
				null, List.of()));

		assertThat(column("last_heartbeat_at", LocalDateTime.class)).isEqualTo(NOW_SECONDS);
		assertThat(column("null_frame_since", LocalDateTime.class)).isEqualTo(NOW_SECONDS);
		assertThat(column("worker_version", String.class)).isEqualTo("0.1.0");
	}

}
