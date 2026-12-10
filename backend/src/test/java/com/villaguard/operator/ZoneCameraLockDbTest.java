package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.camera.CameraHealthStatus;
import com.villaguard.camera.CameraRepository;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.support.MySqlTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 영역 수정이 카메라 행의 다른 값을 되돌리지 않는지 (BE-21, #107 호진님 정리·#112 리뷰).
 * <ul>
 * <li>수신 상태 컬럼(heartbeat·끊김 상태)은 엔티티 저장에서 빠져서, 영역 수정이 카메라를 저장해도 그사이 커밋된 값이 남는다</li>
 * <li>영역 수정도 카메라 행을 잠그고 읽어서, 다른 트랜잭션이 올린 config_updated_at을 보고 그보다 1초 뒤로 올린다</li>
 * </ul>
 * 실제로 커밋해야 잠금이 확인되므로 롤백하지 않는다. 시드 카메라를 건드리지 않으려고 테스트 전용 카메라
 * {@value #CAMERA}와 그 공용 영역을 만들고, 끝나면 지운다.
 */
@Testcontainers(disabledWithoutDocker = true)
class ZoneCameraLockDbTest extends MySqlTestSupport {

	private static final String CAMERA = "cam-be21-test";

	private static final String ZONE = "zone-be21-common";

	private static final String OTHER_ZONE = "zone-be21-common-2";

	@Autowired
	private ZoneService zoneService;

	@Autowired
	private CameraRepository cameraRepository;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	private static RectDto rect(String x) {
		return new RectDto(new BigDecimal(x), new BigDecimal("0.1"), new BigDecimal("0.2"), new BigDecimal("0.3"));
	}

	private static ZoneUpdateRequest commonUpdate(String x) {
		return new ZoneUpdateRequest("BE-21 공용 영역", ZoneType.COMMON, rect(x), null, null);
	}

	@BeforeEach
	void createCameraAndZones() {
		cleanUp();
		// 건물 1(시드)에 테스트 카메라를 만든다. 수신 상태 컬럼은 DB 기본값(NULL·NORMAL)
		this.jdbc.update("INSERT INTO camera (id, building_id, name, width, height) VALUES (?, 1, 'BE-21 테스트', 1280, 720)",
				CAMERA);
		this.zoneService.create(new ZoneCreateRequest(ZONE, CAMERA, "BE-21 공용 영역", ZoneType.COMMON, rect("0.1"),
				null, null));
		this.zoneService.create(new ZoneCreateRequest(OTHER_ZONE, CAMERA, "BE-21 공용 영역 2", ZoneType.COMMON,
				rect("0.5"), null, null));
	}

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM zone_unit WHERE zone_id LIKE 'zone-be21-%'");
		this.jdbc.update("DELETE FROM zone WHERE id LIKE 'zone-be21-%'");
		this.jdbc.update("DELETE FROM camera WHERE id = ?", CAMERA);
	}

	private Map<String, Object> cameraRow() {
		return this.jdbc.queryForMap("SELECT last_heartbeat_at, null_frame_since, worker_version, health_status, "
				+ "down_reason, health_changed_at, config_updated_at FROM camera WHERE id = ?", CAMERA);
	}

	private static LocalDateTime now() {
		return LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
	}

	@Test
	@DisplayName("카메라를 읽은 뒤 heartbeat·끊김 상태가 커밋되고 영역을 수정해도 그 값이 남는다 (#107 재현)")
	void zoneUpdateKeepsHealthColumns() throws Exception {
		LocalDateTime heartbeatAt = now();
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			new TransactionTemplate(this.transactionManager).executeWithoutResult((status) -> {
				// 1. 같은 트랜잭션에서 카메라를 먼저 읽어 둔다 (이 시점 수신 상태는 NULL·NORMAL)
				this.cameraRepository.findById(CAMERA).orElseThrow();
				// 2. 다른 연결에서 heartbeat·끊김 점검이 수신 상태 컬럼만 바꾸고 커밋한다
				try {
					pool.submit(() -> this.jdbc.update("""
							UPDATE camera SET last_heartbeat_at = ?, null_frame_since = ?, worker_version = 'w-1.2.3',
							  health_status = 'DOWN', down_reason = 'VIDEO_STALLED', health_changed_at = ?
							WHERE id = ?
							""", Timestamp.valueOf(heartbeatAt), Timestamp.valueOf(heartbeatAt.minusMinutes(6)),
							Timestamp.valueOf(heartbeatAt), CAMERA))
						.get(10, TimeUnit.SECONDS);
				}
				catch (Exception e) {
					throw new IllegalStateException(e);
				}
				// 3. 같은 트랜잭션에서 영역을 수정한다 → 카메라 저장(config_updated_at)
				this.zoneService.update(ZONE, commonUpdate("0.2"));
			});
		}
		finally {
			pool.shutdownNow();
		}

		Map<String, Object> row = cameraRow();
		assertThat(row.get("last_heartbeat_at")).isEqualTo(heartbeatAt);
		assertThat(row.get("null_frame_since")).isEqualTo(heartbeatAt.minusMinutes(6));
		assertThat(row.get("worker_version")).isEqualTo("w-1.2.3");
		assertThat(row.get("health_status")).isEqualTo("DOWN");
		assertThat(row.get("down_reason")).isEqualTo("VIDEO_STALLED");
		assertThat(row.get("health_changed_at")).isEqualTo(heartbeatAt);
	}

	@Test
	@DisplayName("다른 트랜잭션이 카메라를 잡고 config_updated_at을 올리면, 영역 수정은 기다렸다가 그 값보다 1초 뒤로 올린다")
	void zoneUpdateWaitsForCameraLock() throws Exception {
		// 지금보다 뒤의 값이라 영역 수정이 이 값을 보면 반드시 +1초가 된다. 못 보고 옛 값을 읽으면 "지금"으로 덮어쓴다
		LocalDateTime raised = now().plusHours(1);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<?> holder = pool.submit(() -> {
				new TransactionTemplate(this.transactionManager).executeWithoutResult((status) -> {
					this.jdbc.queryForObject("SELECT id FROM camera WHERE id = ? FOR UPDATE", String.class, CAMERA);
					this.jdbc.update("UPDATE camera SET config_updated_at = ? WHERE id = ?", Timestamp.valueOf(raised),
							CAMERA);
					locked.countDown();
					try {
						release.await(10, TimeUnit.SECONDS);
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				});
				return null;
			});
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

			Future<?> update = pool.submit(() -> this.zoneService.update(OTHER_ZONE, commonUpdate("0.6")));
			// 영역 수정이 카메라 잠금 앞에서 기다리게 한 뒤 앞 트랜잭션을 커밋한다
			Thread.sleep(500);
			assertThat(update.isDone()).isFalse();
			release.countDown();
			holder.get(10, TimeUnit.SECONDS);
			update.get(10, TimeUnit.SECONDS);
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}

		assertThat(cameraRow().get("config_updated_at")).isEqualTo(raised.plusSeconds(1));
	}

	@Test
	@DisplayName("새 카메라의 health_status는 DB 기본값 NORMAL, 엔티티로 읽어도 NORMAL")
	void newCameraHealthDefault() {
		assertThat(cameraRow().get("health_status")).isEqualTo("NORMAL");
		assertThat(this.cameraRepository.findById(CAMERA).orElseThrow().getHealthStatus())
			.isEqualTo(CameraHealthStatus.NORMAL);
	}

}
