package com.villaguard.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * V3 notification.level CHECK 마이그레이션 (BE-15, tables.md 3.13).
 * V2까지만 적용한 DB에 level이 빈 주민 알림 행을 넣고 나머지 마이그레이션을 적용한다.
 * 다른 DB 테스트가 같이 쓰는 컨테이너에는 이미 V3까지 적용돼 있어 빈 행을 넣을 수 없으므로 컨테이너를 따로 띄운다
 */
@Testcontainers(disabledWithoutDocker = true)
class NotificationLevelMigrationTest {

	private static final String SUSPECT_EVENT = "b1500000-0000-4000-8000-000000000001";

	private static final String CAUTION_EVENT = "b1500000-0000-4000-8000-000000000002";

	/** 시드 주민 (201호) */
	private static final long RESIDENT = 3L;

	private static final String CHECK_NAME = "ck_notification_level";

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
		.withDatabaseName("villa_guard")
		.withUsername("villa")
		.withPassword("villa")
		.withUrlParam("connectionTimeZone", "Asia/Seoul")
		.withUrlParam("forceConnectionTimeZoneToSession", "true")
		.withUrlParam("characterEncoding", "UTF-8");

	private static JdbcTemplate jdbc;

	@BeforeAll
	static void migrateWithEmptyLevelRows() {
		jdbc = new JdbcTemplate(
				new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
		flyway("2").migrate();

		insertEvent(SUSPECT_EVENT, "SUSPECT", "INTRUSION_ATTEMPT");
		insertEvent(CAUTION_EVENT, "CAUTION", "LOITERING");
		insertResidentAlert("empty-suspect", SUSPECT_EVENT, null);
		insertResidentAlert("empty-caution", CAUTION_EVENT, null);
		// 상향된 이벤트의 CAUTION 알림: 이벤트는 SUSPECT, 알림은 만든 때의 CAUTION
		insertResidentAlert("caution-before-upgrade", SUSPECT_EVENT, "CAUTION");
		insertOperatorAlert("operator-before", null);

		flyway("latest").migrate();
	}

	@Test
	@DisplayName("level이 빈 주민 알림 행이 남아 있어도 V3가 성공하고, 빈 행은 이벤트 등급으로 채워진다")
	void emptyLevelsAreFilledBeforeCheck() {
		assertThat(jdbc.queryForList("SELECT success FROM flyway_schema_history WHERE version = '3'", Boolean.class))
			.containsExactly(true);
		assertThat(levelOf("empty-suspect")).isEqualTo("SUSPECT");
		assertThat(levelOf("empty-caution")).isEqualTo("CAUTION");
	}

	@Test
	@DisplayName("이미 있던 level은 이벤트 등급과 달라도 바꾸지 않는다 (상향된 이벤트의 CAUTION 알림)")
	void existingLevelIsKept() {
		assertThat(levelOf("caution-before-upgrade")).isEqualTo("CAUTION");
	}

	@Test
	@DisplayName("운영자 알림의 level은 NULL 그대로이고, V3 뒤에도 NULL로 넣을 수 있다")
	void operatorAlertAllowsNull() {
		insertOperatorAlert("operator-after", null);

		assertThat(levelOf("operator-before")).isNull();
		assertThat(levelOf("operator-after")).isNull();
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "DANGER" })
	@DisplayName("주민 알림은 level이 비었거나 CAUTION·SUSPECT가 아니면 INSERT와 UPDATE 모두 DB가 거부한다")
	void invalidResidentLevelIsRejected(String level) {
		assertThatThrownBy(() -> insertResidentAlert("rejected", SUSPECT_EVENT, level))
			.isInstanceOf(DataAccessException.class)
			.rootCause()
			.hasMessageContaining(CHECK_NAME);
		assertThatThrownBy(() -> jdbc.update("UPDATE notification SET level = ? WHERE dedup_key = 'empty-suspect'",
				level))
			.isInstanceOf(DataAccessException.class)
			.rootCause()
			.hasMessageContaining(CHECK_NAME);
	}

	@Test
	@DisplayName("운영자 알림도 level에 CAUTION·SUSPECT가 아닌 값은 넣을 수 없다")
	void invalidOperatorLevelIsRejected() {
		assertThatThrownBy(() -> insertOperatorAlert("operator-rejected", "DANGER"))
			.isInstanceOf(DataAccessException.class)
			.rootCause()
			.hasMessageContaining(CHECK_NAME);
	}

	private static Flyway flyway(String target) {
		return Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.locations("classpath:db/migration", "classpath:db/seed-base")
			.target(target)
			.load();
	}

	private static void insertEvent(String id, String level, String action) {
		jdbc.update("""
				INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version)
				VALUES (?, 'cam-01', 'zone-201-door', ?, ?, '2026-12-01 10:00:00', 0.900, 'test')""", id, level,
				action);
	}

	private static void insertResidentAlert(String dedupKey, String eventId, String level) {
		jdbc.update("""
				INSERT INTO notification (type, level, event_id, recipient_user_id, chat_id, dedup_key)
				VALUES ('RESIDENT_INTRUSION', ?, ?, ?, 920100003, ?)""", level, eventId, RESIDENT, dedupKey);
	}

	private static void insertOperatorAlert(String dedupKey, String level) {
		jdbc.update("""
				INSERT INTO notification (type, level, event_id, chat_id, dedup_key)
				VALUES ('OPERATOR_SUSPICIOUS', ?, ?, -100900000001, ?)""", level, SUSPECT_EVENT, dedupKey);
	}

	private static String levelOf(String dedupKey) {
		return jdbc.queryForObject("SELECT level FROM notification WHERE dedup_key = ?", String.class, dedupKey);
	}

}
