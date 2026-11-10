package com.villaguard.resident;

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
import com.villaguard.event.EventDetailService;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ResponseType;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 같은 이벤트에 신고·응답·첫 열람이 동시에 들어올 때 (여러 기기, 두 탭, 두 번 누름). BE-10.
 * <p>
 * 실제로 커밋해야 잠금이 확인되므로 롤백하지 않는다. 시드에서 응답·신고·열람(주민 3)이 없는 이벤트 01을 쓰고,
 * 끝나면 이 테스트가 넣은 행을 지운다. 판정 동시성(VerdictConcurrencyDbTest)도 01을 쓰지만 판정만 지우므로 겹치지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
class EventResponseConcurrencyDbTest extends MySqlTestSupport {

	private static final String EVENT_ID = "e0000000-0000-4000-8000-000000000001";

	/** 시드 resident201 (201호) */
	private static final AuthUser RESIDENT = new AuthUser(3L, Role.RESIDENT, 2L);

	private static final ReportRequest REPORT = new ReportRequest(ReportReason.RESIDENT_ENTRY, null, false);

	@Autowired
	private EventResponseService responseService;

	@Autowired
	private EventDetailService detailService;

	@Autowired
	private JdbcTemplate jdbc;

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM fp_report WHERE event_id = ?", EVENT_ID);
		this.jdbc.update("DELETE FROM user_response WHERE event_id = ?", EVENT_ID);
		this.jdbc.update("DELETE FROM event_view WHERE event_id = ? AND user_id = ?", EVENT_ID, RESIDENT.userId());
	}

	private int count(String sql) {
		return this.jdbc.queryForObject(sql, Integer.class, EVENT_ID);
	}

	/** 작업들을 한꺼번에 출발시키고 결과(성공 이름 또는 오류 코드)를 모은다 */
	private static List<String> runTogether(List<Callable<String>> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		CountDownLatch start = new CountDownLatch(1);
		List<Future<String>> futures = new ArrayList<>();
		try {
			for (Callable<String> task : tasks) {
				futures.add(pool.submit(() -> {
					start.await();
					try {
						return task.call();
					}
					catch (ApiException e) {
						return e.getErrorCode().name();
					}
				}));
			}
			start.countDown();
			List<String> outcomes = new ArrayList<>();
			for (Future<String> f : futures) {
				outcomes.add(f.get(30, TimeUnit.SECONDS));
			}
			return outcomes;
		}
		finally {
			pool.shutdownNow();
		}
	}

	@RepeatedTest(3)
	@DisplayName("동시에 두 번 신고: 하나는 201, 하나는 409이고 신고·NORMAL 응답은 1건씩")
	void concurrentReports() throws Exception {
		Callable<String> report = () -> {
			this.responseService.report(EVENT_ID, RESIDENT, REPORT);
			return "CREATED";
		};
		List<String> outcomes = runTogether(List.of(report, report));

		assertThat(outcomes).containsExactlyInAnyOrder("CREATED", ErrorCode.REPORT_ALREADY_EXISTS.name());
		assertThat(count("SELECT COUNT(*) FROM fp_report WHERE event_id = ?")).isEqualTo(1);
		// 진 쪽의 NORMAL 응답은 저장되지 않았다 (한 트랜잭션)
		assertThat(count("SELECT COUNT(*) FROM user_response WHERE event_id = ?")).isEqualTo(1);
	}

	@RepeatedTest(3)
	@DisplayName("응답과 신고가 동시에: 어느 순서든 신고 뒤에 저장된 응답은 없다 (신고 후 잠금)")
	void responseAndReport() throws Exception {
		List<String> outcomes = runTogether(List.of(() -> {
			this.responseService.respond(EVENT_ID, RESIDENT, new ResponseRequest(ResponseType.SUSPICIOUS));
			return "RESPONDED";
		}, () -> {
			this.responseService.report(EVENT_ID, RESIDENT, REPORT);
			return "REPORTED";
		}));

		assertThat(outcomes).contains("REPORTED");
		assertThat(outcomes).containsAnyOf("RESPONDED", ErrorCode.RESPONSE_LOCKED.name());
		// 현재 응답(id가 가장 큰 행)은 신고의 NORMAL 응답이어야 한다
		String current = this.jdbc.queryForObject(
				"SELECT response FROM user_response WHERE event_id = ? ORDER BY id DESC LIMIT 1", String.class,
				EVENT_ID);
		assertThat(current).isEqualTo("NORMAL");
		assertThat(count("SELECT COUNT(*) FROM user_response r JOIN fp_report f ON f.event_id = r.event_id "
				+ "WHERE r.event_id = ? AND r.id > f.response_id"))
			.isZero();
	}

	@RepeatedTest(3)
	@DisplayName("같은 사용자가 두 탭에서 동시에 처음 열어도 둘 다 200, 열람 기록은 1행")
	void concurrentFirstView() throws Exception {
		Callable<String> view = () -> {
			this.detailService.get(EVENT_ID, RESIDENT);
			return "OK";
		};
		List<String> outcomes = runTogether(List.of(view, view, view));

		assertThat(outcomes).containsOnly("OK");
		assertThat(this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM event_view WHERE event_id = ? AND user_id = ? AND last_viewed_at >= first_viewed_at",
				Integer.class, EVENT_ID, RESIDENT.userId()))
			.isEqualTo(1);
	}

}
