package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.camera.PointDto;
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

/**
 * 같은 카메라에서 영역 수정과 생성이 동시에 돌 때 교착 없이 둘 다 끝나는지 (#70 리뷰).
 * REPEATABLE READ에서는 수정의 zone_unit DELETE가 남긴 빈 구간 잠금과 생성의 camera 행 잠금이 엇갈려 교착이 났다.
 * ZoneService는 생성·수정을 READ COMMITTED로 돌린다.
 * <p>
 * 실제로 커밋해야 잠금이 확인되므로 롤백하지 않는다. {@code zone-conc-}로 시작하는 영역만 만들고, 끝나면 지운다
 * (다른 DB 테스트가 시드 영역 4개를 확인함).
 */
@Testcontainers(disabledWithoutDocker = true)
class ZoneConcurrencyDbTest extends MySqlTestSupport {

	private static final String CAMERA = "cam-02";

	private static final String BASE_ZONE = "zone-conc-base";

	private static final long UNIT_202 = 3L;

	private static final int ROUNDS = 10;

	@Autowired
	private ZoneService zoneService;

	@Autowired
	private JdbcTemplate jdbc;

	private static RectDto rect(String x) {
		return new RectDto(new BigDecimal(x), new BigDecimal("0.1"), new BigDecimal("0.2"), new BigDecimal("0.3"));
	}

	private static final PointDto DOOR = new PointDto(new BigDecimal("0.3"), new BigDecimal("0.2"));

	@BeforeEach
	void createBaseZone() {
		cleanUp();
		this.zoneService.create(new ZoneCreateRequest(BASE_ZONE, CAMERA, "동시성 기준 영역", ZoneType.PRIVATE, rect("0.1"),
				DOOR, List.of(UNIT_202)));
	}

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM zone_unit WHERE zone_id LIKE 'zone-conc-%'");
		this.jdbc.update("DELETE FROM zone WHERE id LIKE 'zone-conc-%'");
	}

	@Test
	@DisplayName("같은 카메라에서 영역 수정과 새 영역 생성을 동시에 " + ROUNDS + "번: 교착·오류 없이 모두 저장")
	void updateAndCreateOnSameCamera() throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			for (int round = 0; round < ROUNDS; round++) {
				String newZone = "zone-conc-new-" + round;
				String x = (round % 2 == 0) ? "0.15" : "0.1";
				CountDownLatch start = new CountDownLatch(1);
				List<Future<?>> tasks = new ArrayList<>();
				tasks.add(pool.submit(() -> {
					start.await();
					return this.zoneService.update(BASE_ZONE, new ZoneUpdateRequest("동시성 기준 영역", ZoneType.PRIVATE,
							rect(x), DOOR, List.of(UNIT_202)));
				}));
				tasks.add(pool.submit(() -> {
					start.await();
					return this.zoneService.create(new ZoneCreateRequest(newZone, CAMERA, "동시성 새 영역",
							ZoneType.PRIVATE, rect("0.6"), DOOR, List.of(UNIT_202)));
				}));
				start.countDown();
				for (Future<?> task : tasks) {
					// 교착으로 롤백되면 여기서 ExecutionException이 난다
					task.get(30, TimeUnit.SECONDS);
				}
				assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM zone_unit WHERE zone_id = ?", Integer.class,
						newZone))
					.isEqualTo(1);
			}
			assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM zone_unit WHERE zone_id = ?", Integer.class,
					BASE_ZONE))
				.isEqualTo(1);
		}
		finally {
			pool.shutdownNow();
		}
	}

}
