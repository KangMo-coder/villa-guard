package com.villaguard.telegram;

import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.common.time.KstTime;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 텔레그램 계정 연결 DB 테스트 공통 설정. 텔레그램을 켠 설정으로 앱을 올린다(polling은 test 프로필에서 꺼 둠).
 * <p>
 * 동시 요청과 실제 잠금을 보려고 롤백하지 않고 커밋한다. 정리는 WorkerApiDbTestSupport와 같은 방식이다.
 * <ul>
 * <li>연결 코드: 지금 시드에는 없지만, 있어도 지우지 않게 테스트 시작 전에 있던 코드를 기억해 두고 테스트가 만든 코드만 지운다.
 * 개수를 셀 때도 기억해 둔 코드는 뺀다</li>
 * <li>사용자: 시드 값은 V1 기본값(텔레그램 미연결)이다. 값이 있는 행만 되돌려서 손대지 않은 행의 updated_at은 그대로 둔다</li>
 * </ul>
 */
@TestPropertySource(properties = { "app.telegram.bot-token=123456:test-only-token-abcdefghij",
		"app.telegram.bot-username=villa_guard_test_bot", "app.telegram.front-url=http://localhost:5173" })
abstract class TelegramDbTestSupport extends MySqlTestSupport {

	/** 시드 resident201 */
	protected static final long RESIDENT = 3L;

	/** 시드 resident202 */
	protected static final long OTHER_RESIDENT = 4L;

	protected static final String DEEP_LINK_PREFIX = "https://t.me/villa_guard_test_bot?start=";

	@Autowired
	protected TelegramLinkService service;

	@Autowired
	protected UserRepository userRepository;

	@Autowired
	protected TransactionTemplate transactionTemplate;

	@Autowired
	protected JdbcTemplate jdbc;

	/** 테스트 시작 전에 이미 있던 연결 코드 (시드 등). 지우거나 세지 않는다 */
	private List<String> preexistingCodes = List.of();

	@BeforeEach
	void rememberExistingCodes() {
		this.preexistingCodes = this.jdbc.queryForList("SELECT code FROM telegram_link_code", String.class);
		resetUsers();
	}

	@AfterEach
	void cleanUpTelegramData() {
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

	protected String codeOf(TelegramLinkStart start) {
		return start.deepLink().substring(DEEP_LINK_PREFIX.length());
	}

	protected LocalDateTime usedAt(String code) {
		return this.jdbc.queryForObject("SELECT used_at FROM telegram_link_code WHERE code = ?", LocalDateTime.class,
				code);
	}

	protected int unusedCount(long userId) {
		return this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM telegram_link_code WHERE user_id = ? AND used_at IS NULL" + createdByTest(),
				Integer.class, userId);
	}

	protected int codeCount(long userId) {
		return this.jdbc.queryForObject("SELECT COUNT(*) FROM telegram_link_code WHERE user_id = ?" + createdByTest(),
				Integer.class, userId);
	}

	/** users.telegram_chat_id. 미연결이면 null */
	protected Long chatIdOf(long userId) {
		return this.jdbc.queryForObject("SELECT telegram_chat_id FROM users WHERE id = ?", Long.class, userId);
	}

	/** User.linkTelegram으로 연결해 커밋한다 */
	protected void link(long userId, long chatId) {
		this.transactionTemplate.executeWithoutResult((status) -> {
			User user = this.userRepository.findById(userId).orElseThrow();
			user.linkTelegram(chatId, KstTime.now());
		});
	}

	/** 코드를 만료시킨다 (CHECK expires_at > created_at를 지키려고 생성 시각도 같이 앞당김) */
	protected void expire(String code) {
		this.jdbc.update("""
				UPDATE telegram_link_code
				SET created_at = NOW() - INTERVAL 20 MINUTE, expires_at = NOW() - INTERVAL 10 MINUTE
				WHERE code = ?""", code);
	}

}
