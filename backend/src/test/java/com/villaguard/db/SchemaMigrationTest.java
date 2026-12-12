package com.villaguard.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import com.villaguard.support.MySqlTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Flyway 스키마 적용 확인 (BE-7).
 * 컨텍스트가 떴다는 것 자체가 ddl-auto=validate 통과 = 엔티티 13개가 실제 테이블과 맞는다는 뜻이다.
 */
@Testcontainers(disabledWithoutDocker = true)
class SchemaMigrationTest extends MySqlTestSupport {

	private static final List<String> TABLES = List.of("building", "unit", "users", "telegram_link_code", "camera",
			"zone", "zone_unit", "event", "event_view", "user_response", "fp_report", "operator_verdict",
			"notification");

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("Flyway가 스키마 V1, 기본 시드 V1.1, 샘플 시드 V1.2, 시연 영역 V1.3, 알림 등급 V2, 알림 등급 CHECK V3를 순서대로 적용했다")
	void flywayHistory() {
		List<Map<String, Object>> rows = this.jdbc
			.queryForList("SELECT version, script, success FROM flyway_schema_history WHERE version IS NOT NULL "
					+ "ORDER BY installed_rank");

		assertThat(rows).extracting(r -> r.get("version")).containsExactly("1", "1.1", "1.2", "1.3", "2", "3");
		assertThat(rows).extracting(r -> r.get("script"))
			.containsExactly("V1__schema.sql", "V1_1__seed_base.sql", "V1_2__seed_sample.sql",
					"V1_3__cam01_demo_zone.sql", "V2__notification_level.sql",
					"V3__notification_level_check.sql");
		assertThat(rows).allSatisfy(r -> assertThat(r.get("success")).isIn(true, 1));
	}

	@Test
	@DisplayName("docs/schema.sql의 테이블 13개가 모두 만들어졌다")
	void allTablesCreated() {
		List<String> tables = this.jdbc.queryForList(
				"SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()", String.class);

		assertThat(tables).containsAll(TABLES);
	}

	@Test
	@Transactional // 혹시 INSERT가 통과해도 시드를 더럽히지 않게 롤백
	@DisplayName("ddl-auto와 달리 CHECK 제약이 살아 있다 (tables.md 1.1 A5)")
	void checkConstraintsKept() {
		Integer checks = this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM information_schema.check_constraints WHERE constraint_schema = DATABASE()",
				Integer.class);
		assertThat(checks).isPositive();

		// 세대 전용 영역은 도어락 위치 필수 (ck_zone_private_door, D-16)
		assertThatThrownBy(() -> this.jdbc.update("""
				INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height)
				VALUES ('zone-check-test', 'cam-01', '검사용', 'PRIVATE', 0.1, 0.1, 0.1, 0.1)
				""")).isInstanceOf(DataAccessException.class)
			.rootCause()
			.hasMessageContaining("ck_zone_private_door");

		// 주민은 세대가 반드시 있어야 함 (ck_users_role_unit)
		assertThatThrownBy(() -> this.jdbc.update("""
				INSERT INTO users (unit_id, role, login_id, password_hash)
				VALUES (NULL, 'RESIDENT', 'check-test', REPEAT('x', 60))
				""")).isInstanceOf(DataAccessException.class)
			.rootCause()
			.hasMessageContaining("ck_users_role_unit");
	}

	@Test
	@DisplayName("JDBC 세션 시간대가 한국 시간이다: NOW()가 KST와 같다 (tables.md 1장)")
	void sessionTimeZoneIsKst() {
		String timeZone = this.jdbc.queryForObject("SELECT @@session.time_zone", String.class);
		assertThat(timeZone).isIn("Asia/Seoul", "+09:00");

		// DATETIME DEFAULT CURRENT_TIMESTAMP 컬럼이 앱이 넣는 KST 시각과 9시간 어긋나지 않는지
		LocalDateTime dbNow = this.jdbc.queryForObject("SELECT NOW()", LocalDateTime.class);
		LocalDateTime kstNow = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
		assertThat(dbNow).isCloseTo(kstNow, within(1, ChronoUnit.MINUTES));
	}

	@Test
	@DisplayName("JVM 기본 시간대도 한국 시간이다: 앱의 LocalDateTime.now()가 DB NOW()와 같다 (배포 이미지 기본값 UTC 대비)")
	void jvmTimeZoneIsKst() {
		// main()과 같은 KstTime.useAsJvmDefault()를 MySqlTestSupport가 부른다
		assertThat(TimeZone.getDefault().getID()).isEqualTo("Asia/Seoul");

		LocalDateTime dbNow = this.jdbc.queryForObject("SELECT NOW()", LocalDateTime.class);
		assertThat(LocalDateTime.now()).isCloseTo(dbNow, within(1, ChronoUnit.MINUTES));
	}

}
