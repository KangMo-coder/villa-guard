package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * U07 텔레그램 연결 시작·상태·해제 (아키텍처 흐름 C, api-conventions 8.3·9장, tables.md 3.4).
 * <p>
 * 동시 요청과 실제 잠금을 보려고 롤백하지 않고 커밋한다. 정리는 WorkerApiDbTestSupport와 같은 방식이다.
 * <ul>
 * <li>연결 코드: 지금 시드에는 없지만, 있어도 지우지 않게 테스트 시작 전에 있던 코드를 기억해 두고 테스트가 만든 코드만 지운다.
 * 개수를 셀 때도 기억해 둔 코드는 뺀다</li>
 * <li>사용자: 시드 값은 V1 기본값(텔레그램 미연결)이다. 값이 있는 행만 되돌려서 손대지 않은 행의 updated_at은 그대로 둔다</li>
 * </ul>
 */
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = { "app.telegram.bot-token=123456:test-only-token-abcdefghij",
		"app.telegram.bot-username=villa_guard_test_bot", "app.telegram.front-url=http://localhost:5173" })
class TelegramLinkServiceDbTest extends MySqlTestSupport {

	/** 시드 resident201 */
	private static final long RESIDENT = 3L;

	private static final long OTHER_RESIDENT = 4L;

	private static final String DEEP_LINK_PREFIX = "https://t.me/villa_guard_test_bot?start=";

	@Autowired
	private TelegramLinkService service;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@Autowired
	private JdbcTemplate jdbc;

	/** 테스트 시작 전에 이미 있던 연결 코드 (시드 등). 지우거나 세지 않는다 */
	private List<String> preexistingCodes = List.of();

	@BeforeEach
	void rememberExistingCodes() {
		this.preexistingCodes = this.jdbc.queryForList("SELECT code FROM telegram_link_code", String.class);
		resetUsers();
	}

	@AfterEach
	void cleanUp() {
		this.jdbc.update("DELETE FROM telegram_link_code WHERE TRUE" + createdByTest());
		resetUsers();
	}

	private void resetUsers() {
		this.jdbc.update("""
				UPDATE users SET telegram_chat_id = NULL, telegram_linked_at = NULL
				WHERE telegram_chat_id IS NOT NULL OR telegram_linked_at IS NOT NULL
				""");
	}

	/**
	 * 테스트가 만든 코드만 고르는 조건. 코드는 영문·숫자·_·-만 쓸 수 있어서(ck_tlc_code_format) 그대로 따옴표로 감싼다
	 */
	private String createdByTest() {
		if (this.preexistingCodes.isEmpty()) {
			return "";
		}
		return " AND code NOT IN ("
				+ String.join(",", this.preexistingCodes.stream().map((code) -> "'" + code + "'").toList()) + ")";
	}

	private String codeOf(TelegramLinkStart start) {
		assertThat(start.deepLink()).startsWith(DEEP_LINK_PREFIX);
		return start.deepLink().substring(DEEP_LINK_PREFIX.length());
	}

	private LocalDateTime usedAt(String code) {
		return this.jdbc.queryForObject("SELECT used_at FROM telegram_link_code WHERE code = ?", LocalDateTime.class,
				code);
	}

	private int unusedCount(long userId) {
		return this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM telegram_link_code WHERE user_id = ? AND used_at IS NULL" + createdByTest(),
				Integer.class, userId);
	}

	private int codeCount(long userId) {
		return this.jdbc.queryForObject("SELECT COUNT(*) FROM telegram_link_code WHERE user_id = ?" + createdByTest(),
				Integer.class, userId);
	}

	private void link(long userId, long chatId) {
		this.transactionTemplate.executeWithoutResult((status) -> {
			User user = this.userRepository.findById(userId).orElseThrow();
			user.linkTelegram(chatId, KstTime.now());
		});
	}

	@Test
	@DisplayName("연결 시작: 32자 코드(영문·숫자·_·-)를 담은 딥링크, 10분 뒤 만료, 상태 PENDING")
	void start() {
		LocalDateTime before = KstTime.now();
		TelegramLinkStart start = this.service.start(RESIDENT);
		LocalDateTime after = KstTime.now();

		String code = codeOf(start);
		assertThat(code).matches("^[A-Za-z0-9_-]{32}$");
		assertThat(start.status()).isEqualTo("PENDING");
		LocalDateTime expiresAt = this.jdbc.queryForObject(
				"SELECT expires_at FROM telegram_link_code WHERE code = ? AND user_id = ?", LocalDateTime.class, code,
				RESIDENT);
		assertThat(expiresAt).isBetween(before.plusMinutes(10), after.plusMinutes(10));
		assertThat(KstTime.fromApi(start.expiresAt())).isEqualTo(expiresAt);
		assertThat(usedAt(code)).isNull();
	}

	@Test
	@DisplayName("다시 발급하면 이전 미사용 코드는 used_at을 기록해 무효. 미사용 코드는 항상 1개")
	void reissueInvalidatesPrevious() {
		String first = codeOf(this.service.start(RESIDENT));
		String second = codeOf(this.service.start(RESIDENT));

		assertThat(second).isNotEqualTo(first);
		assertThat(usedAt(first)).isNotNull();
		assertThat(usedAt(second)).isNull();
		assertThat(unusedCount(RESIDENT)).isEqualTo(1);
	}

	@Test
	@DisplayName("다른 사용자의 코드는 무효로 만들지 않는다")
	void otherUsersCodeUntouched() {
		String others = codeOf(this.service.start(OTHER_RESIDENT));
		this.service.start(RESIDENT);

		assertThat(usedAt(others)).isNull();
	}

	@Test
	@DisplayName("이미 연결됐으면 409 TELEGRAM_ALREADY_LINKED이고 코드를 만들지 않음")
	void alreadyLinked() {
		link(RESIDENT, 920100003L);

		ApiException e = catchThrowableOfType(ApiException.class, () -> this.service.start(RESIDENT));

		assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TELEGRAM_ALREADY_LINKED);
		assertThat(codeCount(RESIDENT)).isZero();
	}

	@Test
	@DisplayName("상태: 코드가 없으면 NOT_LINKED")
	void statusNotLinked() {
		TelegramLinkStatus status = this.service.status(RESIDENT);

		assertThat(status.status()).isEqualTo(TelegramLinkStatus.Value.NOT_LINKED);
		assertThat(status.linkedAt()).isNull();
		assertThat(status.expiresAt()).isNull();
	}

	@Test
	@DisplayName("상태: 만료 전 미사용 코드가 있으면 PENDING과 그 만료 시각")
	void statusPending() {
		TelegramLinkStart start = this.service.start(RESIDENT);

		TelegramLinkStatus status = this.service.status(RESIDENT);

		assertThat(status.status()).isEqualTo(TelegramLinkStatus.Value.PENDING);
		assertThat(status.expiresAt()).isEqualTo(start.expiresAt());
		assertThat(status.linkedAt()).isNull();
	}

	@Test
	@DisplayName("상태: 미사용 코드가 만료됐으면 EXPIRED")
	void statusExpired() {
		String code = codeOf(this.service.start(RESIDENT));
		this.jdbc.update("""
				UPDATE telegram_link_code
				SET created_at = NOW() - INTERVAL 20 MINUTE, expires_at = NOW() - INTERVAL 10 MINUTE
				WHERE code = ?""", code);

		TelegramLinkStatus status = this.service.status(RESIDENT);

		assertThat(status.status()).isEqualTo(TelegramLinkStatus.Value.EXPIRED);
		assertThat(status.expiresAt()).isNull();
	}

	@Test
	@DisplayName("상태: 연결됐으면 LINKED와 연결 시각 (User.linkTelegram)")
	void statusLinked() {
		this.service.start(RESIDENT);
		link(RESIDENT, 920100003L);

		TelegramLinkStatus status = this.service.status(RESIDENT);

		assertThat(status.status()).isEqualTo(TelegramLinkStatus.Value.LINKED);
		assertThat(status.linkedAt()).isNotNull();
		assertThat(status.expiresAt()).isNull();
		assertThat(this.jdbc.queryForObject("SELECT telegram_chat_id FROM users WHERE id = ?", Long.class, RESIDENT))
			.isEqualTo(920100003L);
	}

	@Test
	@DisplayName("해제: chat_id·연결 시각을 지우고(User.unlinkTelegram) 상태는 NOT_LINKED")
	void unlinkLinked() {
		link(RESIDENT, 920100003L);

		this.service.unlink(RESIDENT);

		assertThat(this.jdbc.queryForMap("SELECT telegram_chat_id, telegram_linked_at FROM users WHERE id = ?",
				RESIDENT))
			.containsEntry("telegram_chat_id", null)
			.containsEntry("telegram_linked_at", null);
		assertThat(this.service.status(RESIDENT).status()).isEqualTo(TelegramLinkStatus.Value.NOT_LINKED);
	}

	@Test
	@DisplayName("연결 대기 중 해제(연결 취소): 미사용 코드를 무효로 해서 상태는 NOT_LINKED")
	void unlinkPendingCancels() {
		String code = codeOf(this.service.start(RESIDENT));

		this.service.unlink(RESIDENT);

		assertThat(usedAt(code)).isNotNull();
		assertThat(this.service.status(RESIDENT).status()).isEqualTo(TelegramLinkStatus.Value.NOT_LINKED);
	}

	@Test
	@DisplayName("이미 미연결이어도 해제는 오류 없이 끝남 (재시도 안전)")
	void unlinkTwice() {
		this.service.unlink(RESIDENT);
		this.service.unlink(RESIDENT);

		assertThat(this.service.status(RESIDENT).status()).isEqualTo(TelegramLinkStatus.Value.NOT_LINKED);
	}

	@Test
	@DisplayName("같은 사용자가 동시에 연결 시작을 눌러도 오류 없이 끝나고 미사용 코드는 1개 (사용자 행 잠금)")
	void concurrentStart() throws Exception {
		int rounds = 5;
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			for (int round = 0; round < rounds; round++) {
				CountDownLatch go = new CountDownLatch(1);
				List<Future<TelegramLinkStart>> tasks = new ArrayList<>();
				for (int i = 0; i < 2; i++) {
					tasks.add(pool.submit(() -> {
						go.await();
						return this.service.start(RESIDENT);
					}));
				}
				go.countDown();
				for (Future<TelegramLinkStart> task : tasks) {
					// 교착이나 잠금 오류가 나면 ExecutionException
					task.get(30, TimeUnit.SECONDS);
				}
				assertThat(unusedCount(RESIDENT)).isEqualTo(1);
			}
			assertThat(codeCount(RESIDENT)).isEqualTo(rounds * 2);
		}
		finally {
			pool.shutdownNow();
		}
	}

}
