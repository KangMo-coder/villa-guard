package com.villaguard.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.villaguard.security.JwtTokenProvider;
import com.villaguard.support.WorkerApiDbTestSupport;
import com.villaguard.user.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * U07 주의 알림 설정을 실제 MySQL까지 통과시켜 확인한다 (D-10, tables.md 3.3).
 * 바꾼 값이 BE-4 알림 대상 결정(CAUTION은 주의 알림을 켠 사용자만)에 그대로 쓰이는지도 본다.
 * <p>
 * 시드: resident201(user 3, 201호) ← zone-201-door(cam-01), resident202(user 4, 202호).
 * 사용자 값(텔레그램 연결·주의 알림)과 테스트 이벤트의 정리는 WorkerApiDbTestSupport가 한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class AlertSettingsApiDbTest extends WorkerApiDbTestSupport {

	private static final String PATH = "/api/me/settings";

	private static final long RESIDENT_201 = 3L;

	private static final long RESIDENT_202 = 4L;

	private static final long CHAT_201 = 920100001L;

	/** 시드 이벤트와 겹치지 않는 감지 시각 (ResidentAlertTest와 같은 기준) */
	private static final String BASE = "2027-01-01T10:00:00+09:00";

	private static final String BASE_PLUS_1M = "2027-01-01T10:01:00+09:00";

	@Autowired
	private JwtTokenProvider tokenProvider;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private DataSource dataSource;

	private String bearer(long userId) {
		return "Bearer " + this.tokenProvider.issue(this.userRepository.findById(userId).orElseThrow());
	}

	private ResultActions getSettings(long userId) throws Exception {
		return this.mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer(userId)));
	}

	private ResultActions patchSettings(long userId, boolean enabled) throws Exception {
		return this.mockMvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, bearer(userId))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"caution_alert_enabled\": " + enabled + "}"));
	}

	private boolean storedEnabled(long userId) {
		Boolean value = this.jdbc.queryForObject("SELECT caution_alert_enabled FROM users WHERE id = ?", Boolean.class,
				userId);
		return Boolean.TRUE.equals(value);
	}

	private void linkTelegram(long userId, long chatId) {
		this.jdbc.update("UPDATE users SET telegram_chat_id = ?, telegram_linked_at = ? WHERE id = ?", chatId,
				LocalDateTime.of(2026, 12, 1, 9, 0, 0), userId);
	}

	private int notificationsOf(String eventId) {
		return count("SELECT COUNT(*) FROM notification WHERE event_id = ?", eventId);
	}

	@Test
	@DisplayName("조회: 시드 주민의 주의 알림은 기본으로 꺼져 있다 (D-10)")
	void defaultOff() throws Exception {
		getSettings(RESIDENT_201).andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":false}""", true));
	}

	@Test
	@DisplayName("켜기·끄기: PATCH 값이 users.caution_alert_enabled에 저장되고 조회에도 보인다")
	void enableAndDisable() throws Exception {
		patchSettings(RESIDENT_201, true).andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":true}""", true));
		assertThat(storedEnabled(RESIDENT_201)).isTrue();
		getSettings(RESIDENT_201).andExpect(content().json("""
				{"caution_alert_enabled":true}""", true));

		patchSettings(RESIDENT_201, false).andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":false}""", true));
		assertThat(storedEnabled(RESIDENT_201)).isFalse();
	}

	@Test
	@DisplayName("같은 값 다시 보내기: 오류 없이 200과 같은 값, DB 값도 그대로")
	void sameValueAgain() throws Exception {
		patchSettings(RESIDENT_201, true).andExpect(status().isOk());
		patchSettings(RESIDENT_201, true).andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":true}""", true));
		assertThat(storedEnabled(RESIDENT_201)).isTrue();

		// 이미 꺼져 있는 사용자가 끄기를 보내도 200
		patchSettings(RESIDENT_202, false).andExpect(status().isOk())
			.andExpect(content().json("""
					{"caution_alert_enabled":false}""", true));
		assertThat(storedEnabled(RESIDENT_202)).isFalse();
	}

	@Test
	@DisplayName("내 설정만 바뀐다: 같은 건물의 다른 주민 설정은 그대로")
	void onlyMine() throws Exception {
		patchSettings(RESIDENT_201, true).andExpect(status().isOk());

		assertThat(storedEnabled(RESIDENT_201)).isTrue();
		assertThat(storedEnabled(RESIDENT_202)).isFalse();
	}

	@Test
	@DisplayName("설정을 바꿔도 텔레그램 연결(chat_id·연결 시각)은 그대로")
	void keepsTelegramLink() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);

		patchSettings(RESIDENT_201, true).andExpect(status().isOk());

		Map<String, Object> row = this.jdbc
			.queryForMap("SELECT telegram_chat_id, telegram_linked_at FROM users WHERE id = ?", RESIDENT_201);
		assertThat(((Number) row.get("telegram_chat_id")).longValue()).isEqualTo(CHAT_201);
		assertThat(row.get("telegram_linked_at")).isNotNull();
	}

	@Test
	@DisplayName("텔레그램 연결이 커밋되기 전에 설정을 바꿔도 연결이 지워지지 않는다 (사용자 행 잠금)")
	void concurrentLinkIsNotOverwritten() throws Exception {
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try (Connection other = this.dataSource.getConnection()) {
			// 다른 트랜잭션이 사용자 행을 바꾸고 아직 커밋하지 않은 상태 (텔레그램 /start 처리와 같은 상황)
			other.setAutoCommit(false);
			try (PreparedStatement update = other.prepareStatement(
					"UPDATE users SET telegram_chat_id = ?, telegram_linked_at = NOW() WHERE id = ?")) {
				update.setLong(1, CHAT_201);
				update.setLong(2, RESIDENT_201);
				update.executeUpdate();
			}
			String token = bearer(RESIDENT_201);
			Future<Integer> patchStatus = pool.submit(() -> this.mockMvc
				.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, token)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"caution_alert_enabled\": true}"))
				.andReturn()
				.getResponse()
				.getStatus());
			// PATCH가 사용자 행을 읽으러 들어갈 시간을 준다. 잠그지 않으면 이 사이에 연결 전 값(NULL)을 읽는다
			Thread.sleep(500);
			other.commit();

			assertThat(patchStatus.get(30, TimeUnit.SECONDS)).isEqualTo(200);
		}
		finally {
			pool.shutdownNow();
		}

		Map<String, Object> row = this.jdbc.queryForMap(
				"SELECT telegram_chat_id, caution_alert_enabled FROM users WHERE id = ?", RESIDENT_201);
		assertThat(row.get("telegram_chat_id")).isNotNull();
		assertThat(((Number) row.get("telegram_chat_id")).longValue()).isEqualTo(CHAT_201);
		assertThat(storedEnabled(RESIDENT_201)).isTrue();
	}

	@Test
	@DisplayName("켠 뒤 세대 전용 영역에 CAUTION 이벤트가 들어오면 그 주민의 알림 작업(PENDING, 등급 CAUTION)이 생긴다 (BE-4)")
	void enabledCautionCreatesNotification() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		patchSettings(RESIDENT_201, true).andExpect(status().isOk());

		String eventId = testEventId(1);
		postEvent(eventJson(eventId, "cam-01", "zone-201-door", "CAUTION", "LOITERING", BASE))
			.andExpect(status().isCreated());

		Map<String, Object> row = this.jdbc.queryForMap(
				"SELECT recipient_user_id, level, status FROM notification WHERE event_id = ?", eventId);
		assertThat(((Number) row.get("recipient_user_id")).longValue()).isEqualTo(RESIDENT_201);
		assertThat(row.get("level")).isEqualTo("CAUTION");
		assertThat(row.get("status")).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("끈 뒤 CAUTION 이벤트에는 알림 작업이 없고, SUSPECT는 설정과 관계없이 생긴다 (D-10)")
	void disabledCautionCreatesNoNotification() throws Exception {
		linkTelegram(RESIDENT_201, CHAT_201);
		patchSettings(RESIDENT_201, true).andExpect(status().isOk());
		patchSettings(RESIDENT_201, false).andExpect(status().isOk());

		String caution = testEventId(1);
		postEvent(eventJson(caution, "cam-01", "zone-201-door", "CAUTION", "LOITERING", BASE))
			.andExpect(status().isCreated());
		assertThat(notificationsOf(caution)).isZero();

		// 등급이 달라 5분 재발송 제한과 무관
		String suspect = testEventId(2);
		postEvent(eventJson(suspect, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", BASE_PLUS_1M))
			.andExpect(status().isCreated());
		assertThat(notificationsOf(suspect)).isEqualTo(1);
	}

}
