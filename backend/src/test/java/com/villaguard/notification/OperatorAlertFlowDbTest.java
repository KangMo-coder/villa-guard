package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.ResponseType;
import com.villaguard.resident.EventResponseService;
import com.villaguard.resident.ResponseRequest;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MutableClock;
import com.villaguard.support.WorkerApiDbTestSupport;
import com.villaguard.telegram.TelegramClient;
import com.villaguard.user.Role;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * 감지 25시간 뒤의 '실제 의심' 응답이 운영자에게 발송되기까지의 흐름 (BE-22, D-10, tables.md 3.13 24시간 정리).
 * 이벤트 수신(POST /api/events) → 응답 저장(EventResponseService) → 발송 작업자를 실제 MySQL에서 차례로 거친다. 텔레그램만 목이다.
 * <p>
 * 알림 행의 created_at·next_attempt_at은 DB가 넣은 실제 현재 시각이다. 이 값을 고치지 않고, 발송 직전에 테스트 시계를 DB 시각으로 맞춘다.
 * <p>
 * 발송 작업자가 다른 트랜잭션에서 행을 봐야 해서 롤백하지 않는다. 응답은 여기서 지우고 알림·이벤트·텔레그램 연결은
 * WorkerApiDbTestSupport가 되돌린다. 모두 끝난 뒤 시작 전 상태와 같은지 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = "app.telegram.operator-chat-id=" + OperatorAlertDbTest.OPERATOR_CHAT)
class OperatorAlertFlowDbTest extends WorkerApiDbTestSupport {

	/** 시드 resident201 (201호, zone-201-door) */
	private static final long RESIDENT_ID = 3L;

	private static final AuthUser RESIDENT = new AuthUser(RESIDENT_ID, Role.RESIDENT, 2L);

	private static final long RESIDENT_CHAT = 920100003L;

	private static final String EVENT_ID = testEventId(1);

	@TestConfiguration
	static class TestClock {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(KstTime.now());
		}

	}

	@Autowired
	private NotificationSendService sendService;

	@Autowired
	private EventResponseService responseService;

	@Autowired
	private MutableClock clock;

	private final TelegramClient client = mock(TelegramClient.class);

	private NotificationDispatcher dispatcher;

	private static List<Map<String, Object>> stateBefore;

	@BeforeAll
	static void rememberState(@Autowired JdbcTemplate jdbc) {
		stateBefore = state(jdbc);
	}

	@AfterAll
	static void stateIsRestored(@Autowired JdbcTemplate jdbc) {
		assertThat(state(jdbc)).as("사용자의 텔레그램 연결·주의 알림 설정과 이벤트·응답·알림 행 수").isEqualTo(stateBefore);
	}

	@BeforeEach
	void setUp() {
		// 시드나 다른 테스트의 알림을 가져가 SENT로 바꾸지 않게, PENDING이 남아 있으면 바로 멈춘다
		assertThat(count("SELECT COUNT(*) FROM notification WHERE status = 'PENDING'")).as("이미 있는 PENDING 알림").isZero();
		this.jdbc.update("UPDATE users SET telegram_chat_id = ?, telegram_linked_at = NOW() WHERE id = ?",
				RESIDENT_CHAT, RESIDENT_ID);
		this.dispatcher = new NotificationDispatcher(this.sendService, this.client,
				new NotificationMessageFormatter("http://localhost:5173"), this.clock,
				(duration) -> this.clock.advance(duration));
	}

	/** 이벤트를 지우기 전에(WorkerApiDbTestSupport) 응답부터 지운다 */
	@AfterEach
	void cleanUpResponses() {
		this.jdbc.update("DELETE FROM user_response WHERE event_id LIKE ?", TEST_ID_PREFIX + "%");
	}

	private static List<Map<String, Object>> state(JdbcTemplate jdbc) {
		return jdbc.queryForList("""
				SELECT id, telegram_chat_id, telegram_linked_at, caution_alert_enabled,
				       (SELECT COUNT(*) FROM event) AS events,
				       (SELECT COUNT(*) FROM user_response) AS responses,
				       (SELECT COUNT(*) FROM notification) AS notifications
				FROM users ORDER BY id""");
	}

	/** 201호 문 앞에서 25시간 전에 감지된 SUSPECT 이벤트를 워커 API로 보낸다 */
	private void receiveEventDetected25HoursAgo() throws Exception {
		String startedAt = KstTime.toApi(dbNow().minusHours(25)).toString();
		postEvent(eventJson(EVENT_ID, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", startedAt))
			.andExpect(status().isCreated());
	}

	private void respond(ResponseType response) {
		this.responseService.respond(EVENT_ID, RESIDENT, new ResponseRequest(response));
	}

	private void dispatch() {
		this.clock.set(dbNow());
		this.dispatcher.runOnce();
	}

	private LocalDateTime dbNow() {
		return this.jdbc.queryForObject("SELECT NOW()", LocalDateTime.class);
	}

	/** 이 이벤트의 해당 유형 알림. 1건이 아니면 예외 */
	private Map<String, Object> alert(NotificationType type) {
		return this.jdbc.queryForMap(
				"SELECT status, attempt_count, last_error FROM notification WHERE event_id = ? AND type = ?", EVENT_ID,
				type.name());
	}

	@Test
	@DisplayName("25시간 전에 감지된 이벤트에 지금 '실제 의심'으로 응답하면 운영자 알림은 발송되고, 그 이벤트의 주민 알림은 FAILED로 막힌다")
	void lateResponseAlertsOperatorOnly() throws Exception {
		receiveEventDetected25HoursAgo();
		respond(ResponseType.SUSPICIOUS);
		assertThat(alert(NotificationType.RESIDENT_INTRUSION)).containsEntry("status", "PENDING");
		assertThat(alert(NotificationType.OPERATOR_SUSPICIOUS)).containsEntry("status", "PENDING");

		dispatch();

		assertThat(alert(NotificationType.OPERATOR_SUSPICIOUS)).containsEntry("status", "SENT")
			.containsEntry("attempt_count", 1);
		then(this.client).should()
			.sendMessage(eq(OperatorAlertDbTest.OPERATOR_CHAT), contains("주민 실제 의심 응답"));
		assertThat(alert(NotificationType.RESIDENT_INTRUSION)).containsEntry("status", "FAILED")
			.containsEntry("last_error", "감지 후 24시간 안에 보내지 못함")
			.containsEntry("attempt_count", 0);
		then(this.client).should(never()).sendMessage(eq(RESIDENT_CHAT), anyString());
	}

	@Test
	@DisplayName("25시간 전 이벤트의 응답을 '실제 의심' → '잘 모르겠어요' → '실제 의심'으로 바꿔도 운영자 알림은 한 번만 발송된다")
	void changedResponseAlertsOperatorOnce() throws Exception {
		receiveEventDetected25HoursAgo();
		respond(ResponseType.SUSPICIOUS);
		dispatch();
		assertThat(alert(NotificationType.OPERATOR_SUSPICIOUS)).containsEntry("status", "SENT");

		respond(ResponseType.UNSURE);
		respond(ResponseType.SUSPICIOUS);
		dispatch();

		assertThat(count("SELECT COUNT(*) FROM user_response WHERE event_id = ?", EVENT_ID)).isEqualTo(3);
		assertThat(alert(NotificationType.OPERATOR_SUSPICIOUS)).containsEntry("status", "SENT")
			.containsEntry("attempt_count", 1);
		then(this.client).should(times(1)).sendMessage(anyLong(), anyString());
		then(this.client).should().sendMessage(eq(OperatorAlertDbTest.OPERATOR_CHAT), anyString());
	}

}
