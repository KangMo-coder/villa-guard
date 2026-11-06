package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.VerdictType;
import com.villaguard.support.MySqlTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 같은 이벤트에 판정 두 개가 동시에 들어올 때 (운영자가 두 번 누르거나 두 탭에서 저장).
 * 하나만 저장되고 나머지는 409 VERDICT_ALREADY_EXISTS여야 한다 (D-06, 이벤트당 1회).
 * <p>
 * 실제로 커밋해야 잠금이 확인되므로 롤백하지 않는다. 시드에 판정·신고가 없는 이벤트 01을 쓰고, 끝나면 판정을 지운다.
 */
@Testcontainers(disabledWithoutDocker = true)
class VerdictConcurrencyDbTest extends MySqlTestSupport {

	private static final String EVENT_ID = "e0000000-0000-4000-8000-000000000001";

	@Autowired
	private VerdictService verdictService;

	@Autowired
	private JdbcTemplate jdbc;

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM operator_verdict WHERE event_id = ?", EVENT_ID);
	}

	@RepeatedTest(3)
	@DisplayName("동시에 두 번 판정: 하나는 201, 하나는 409이고 DB에는 1건")
	void concurrentVerdicts() throws Exception {
		int threads = 2;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<String>> results = new ArrayList<>();
		try {
			for (int i = 0; i < threads; i++) {
				String note = "동시 판정 " + i;
				Callable<String> task = () -> {
					start.await();
					try {
						this.verdictService.create(EVENT_ID, VerdictServiceDbTest.OPERATOR,
								new VerdictRequest(VerdictType.INCONCLUSIVE, note));
						return "CREATED";
					}
					catch (ApiException e) {
						return e.getErrorCode().name();
					}
				};
				results.add(pool.submit(task));
			}
			start.countDown();

			List<String> outcomes = new ArrayList<>();
			for (Future<String> f : results) {
				outcomes.add(f.get(30, TimeUnit.SECONDS));
			}
			assertThat(outcomes).containsExactlyInAnyOrder("CREATED", ErrorCode.VERDICT_ALREADY_EXISTS.name());
			assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM operator_verdict WHERE event_id = ?",
					Integer.class, EVENT_ID))
				.isEqualTo(1);
		}
		finally {
			pool.shutdownNow();
		}
	}

}
