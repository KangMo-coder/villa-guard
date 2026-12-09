package com.villaguard.notification;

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
import com.villaguard.event.ResponseType;
import com.villaguard.resident.EventResponseService;
import com.villaguard.resident.ResponseRequest;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * 같은 이벤트에 '실제 의심' 응답이 동시에 들어올 때 운영자 알림은 1건인지 (BE-16, D-06 이벤트당 1회).
 * 응답 저장이 이벤트 행을 먼저 잠그므로 뒤 요청은 앞 요청이 커밋한 알림 행을 보고 만들지 않는다.
 * <p>
 * 실제로 커밋해야 잠금이 확인되므로 롤백하지 않는다. 이 테스트만 쓰는 이벤트(zone-201-door, id 접두어 c0000000-)와
 * resident201(201호)을 쓰고, 같은 세대의 두 번째 사용자는 테스트 동안만 넣는다(비밀번호 해시는 resident201 값을 복사).
 * 끝나면 그 이벤트의 응답·운영자 알림·이벤트와 두 번째 사용자를 지운다. 운영자 알림(PENDING)이 남으면
 * NotificationDispatchDbTest가 시작할 때 멈추므로 알림 행까지 지운다. 설정은 OperatorAlertDbTest와 같아 컨텍스트를 같이 쓴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = "app.telegram.operator-chat-id=" + OperatorAlertDbTest.OPERATOR_CHAT)
class OperatorAlertConcurrencyDbTest extends MySqlTestSupport {

	/** 이 테스트만 쓰는 이벤트 (다른 테스트의 a0000000-·b0000000-·e0000000-·f0000000-와 겹치지 않음) */
	private static final String EVENT_ID = "c0000000-0000-4000-8000-000000000001";

	/** 시드 resident201 (201호) */
	private static final long RESIDENT_ID = 3L;

	private static final AuthUser RESIDENT = new AuthUser(RESIDENT_ID, Role.RESIDENT, 2L);

	/** 테스트 동안만 넣는 201호의 두 번째 사용자 (D-09 세대 1 : 사용자 N) */
	private static final long SECOND_USER_ID = 9101L;

	private static final AuthUser SECOND = new AuthUser(SECOND_USER_ID, Role.RESIDENT, 2L);

	private static final ResponseRequest SUSPICIOUS = new ResponseRequest(ResponseType.SUSPICIOUS);

	@Autowired
	private EventResponseService responseService;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void setUp() {
		cleanUp();
		this.jdbc.update("""
				INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version)
				VALUES (?, 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', NOW(), 0.900, 'test')""",
				EVENT_ID);
		this.jdbc.update("""
				INSERT INTO users (id, unit_id, role, login_id, password_hash)
				SELECT ?, unit_id, 'RESIDENT', 't-concurrency-201b', password_hash FROM users WHERE id = ?""",
				SECOND_USER_ID, RESIDENT_ID);
	}

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM notification WHERE event_id = ? AND type = 'OPERATOR_SUSPICIOUS'", EVENT_ID);
		this.jdbc.update("DELETE FROM user_response WHERE event_id = ?", EVENT_ID);
		this.jdbc.update("DELETE FROM event WHERE id = ?", EVENT_ID);
		this.jdbc.update("DELETE FROM users WHERE id = ?", SECOND_USER_ID);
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

	private Callable<String> respond(AuthUser resident) {
		return () -> {
			this.responseService.respond(EVENT_ID, resident, SUSPICIOUS);
			return "RESPONDED";
		};
	}

	@RepeatedTest(3)
	@DisplayName("같은 세대 두 사람이 동시에 '실제 의심'을 보내면 둘 다 저장되고 운영자 알림은 1건")
	void sameUnitTwoUsers() throws Exception {
		List<String> outcomes = runTogether(List.of(respond(RESIDENT), respond(SECOND)));

		assertThat(outcomes).containsOnly("RESPONDED");
		assertThat(count("SELECT COUNT(*) FROM user_response WHERE event_id = ? AND response = 'SUSPICIOUS'"))
			.isEqualTo(2);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ? AND type = 'OPERATOR_SUSPICIOUS'"))
			.isEqualTo(1);
	}

	@RepeatedTest(3)
	@DisplayName("한 사용자가 두 탭에서 동시에 '실제 의심'을 보내도 둘 다 저장되고 운영자 알림은 1건")
	void sameUserTwoTabs() throws Exception {
		List<String> outcomes = runTogether(List.of(respond(RESIDENT), respond(RESIDENT)));

		assertThat(outcomes).containsOnly("RESPONDED");
		assertThat(count("SELECT COUNT(*) FROM user_response WHERE event_id = ? AND response = 'SUSPICIOUS'"))
			.isEqualTo(2);
		assertThat(count("SELECT COUNT(*) FROM notification WHERE event_id = ? AND type = 'OPERATOR_SUSPICIOUS'"))
			.isEqualTo(1);
	}

}
