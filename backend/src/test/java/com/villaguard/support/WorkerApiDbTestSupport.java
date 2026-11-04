package com.villaguard.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.security.WorkerApiKeyFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 워커 API를 실제 MySQL까지 통과시켜 확인하는 DB 테스트 공통 설정 (BE-4).
 * <p>
 * 동시 요청과 PK 중복 처리를 실제 커밋으로 확인해야 해서 테스트를 트랜잭션으로 감싸지 않는다.
 * 그래서 테스트가 만든 데이터는 매번 지운다. 컨테이너를 다른 DB 테스트(SeedDataTest의 이벤트 10개 확인 등)와
 * 같이 쓰기 때문이다.
 * <ul>
 * <li>테스트 이벤트 id는 {@link #TEST_ID_PREFIX}로 시작하게 만든다 ({@link #testEventId})</li>
 * <li>시드 사용자의 텔레그램 연결·주의 알림 설정은 시드 상태(미연결·OFF)로 되돌린다</li>
 * </ul>
 */
@AutoConfigureMockMvc
public abstract class WorkerApiDbTestSupport extends MySqlTestSupport {

	/** application-test.yml의 app.worker.api-key */
	protected static final String WORKER_KEY = "test-only-worker-key-0123456789abcdefghij";

	protected static final String TEST_ID_PREFIX = "a0000000-0000-4000-8000-";

	@Autowired
	protected MockMvc mockMvc;

	@Autowired
	protected JdbcTemplate jdbc;

	/** 테스트용 UUID v4 (예: 7 → a0000000-0000-4000-8000-000000000007) */
	protected static String testEventId(int n) {
		return TEST_ID_PREFIX + "%012d".formatted(n);
	}

	/**
	 * 테스트 전후로 같은 정리를 한다. 앞에서도 하는 이유: 이전 실행이 중간에 죽어 남은 데이터가 있어도 깨끗한 상태에서 시작하려고.
	 * <p>
	 * 사용자 값은 시드 상태로 되돌린다. seed-base는 users에 텔레그램·주의 알림 컬럼을 넣지 않고 seed-sample은 users를
	 * 바꾸지 않으므로 V1 기본값(telegram_chat_id·telegram_linked_at NULL, caution_alert_enabled FALSE)이 시드 값이다.
	 * 값이 다른 행만 바꿔서 손대지 않은 행의 updated_at(ON UPDATE)은 그대로 둔다.
	 */
	@BeforeEach
	@AfterEach
	void cleanUpWorkerApiData() {
		this.jdbc.update("DELETE FROM notification WHERE event_id LIKE ?", TEST_ID_PREFIX + "%");
		this.jdbc.update("DELETE FROM event WHERE id LIKE ?", TEST_ID_PREFIX + "%");
		this.jdbc.update("""
				UPDATE users SET telegram_chat_id = NULL, telegram_linked_at = NULL, caution_alert_enabled = FALSE
				WHERE telegram_chat_id IS NOT NULL OR telegram_linked_at IS NOT NULL OR caution_alert_enabled
				""");
	}

	protected ResultActions postEvent(String json) throws Exception {
		return this.mockMvc.perform(post("/api/events").header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json));
	}

	/** 기본값으로 채운 POST 본문. 바꿀 값만 인자로 준다 */
	protected static String eventJson(String eventId, String cameraId, String zoneId, String level, String action,
			String startedAt) {
		return """
				{
				  "event_id": "%s",
				  "camera_id": "%s",
				  "zone_id": "%s",
				  "level": "%s",
				  "action": "%s",
				  "started_at": "%s",
				  "confidence": 0.91,
				  "model_version": "door-gru-0.1",
				  "debug": { "track_id": 3, "fine_code": null }
				}
				""".formatted(eventId, cameraId, zoneId, level, action, startedAt);
	}

	protected int count(String sql, Object... args) {
		Integer n = this.jdbc.queryForObject(sql, Integer.class, args);
		return (n != null) ? n : 0;
	}

	/** 작업들을 여러 스레드에서 같은 순간에 시작시키고 결과를 모은다 (동시 요청 재현) */
	protected static <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		CountDownLatch ready = new CountDownLatch(tasks.size());
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<T>> futures = new ArrayList<>();
			for (Callable<T> task : tasks) {
				futures.add(pool.submit(() -> {
					ready.countDown();
					start.await();
					return task.call();
				}));
			}
			ready.await(10, TimeUnit.SECONDS);
			start.countDown();
			List<T> results = new ArrayList<>();
			for (Future<T> future : futures) {
				results.add(future.get(60, TimeUnit.SECONDS));
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

}
