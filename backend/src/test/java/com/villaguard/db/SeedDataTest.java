package com.villaguard.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import com.villaguard.auth.AuthService;
import com.villaguard.auth.dto.LoginRequest;
import com.villaguard.auth.dto.LoginResponse;
import com.villaguard.camera.Zone;
import com.villaguard.camera.ZoneType;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UserResponse;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.Role;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시드 데이터 확인 (BE-7, db/seed-base/V1_1__seed_base.sql + db/seed-sample/V1_2__seed_sample.sql
 * + db/seed-base/V1_3__cam01_demo_zone.sql).
 * 작업 명세 출력: 건물 1, 세대 4, 주민 + 운영자 1, 카메라 2, 영역 4(세대 전용 3, 공용 1), 이벤트 10(CAUTION·SUSPECT, 응답·판정 일부)
 * 주민 수는 노션 결정 문서 D-09(세대당 대표 계정 1개)를 따라 4명이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class SeedDataTest extends MySqlTestSupport {

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private EntityManager em;

	@Autowired
	private AuthService authService;

	@Autowired
	private UserRepository userRepository;

	private int count(String sql) {
		Integer n = this.jdbc.queryForObject(sql, Integer.class);
		return (n != null) ? n : 0;
	}

	@Test
	@DisplayName("작업 명세의 건수와 같다: 건물 1, 세대 4, 카메라 2, 영역 4(전용 3·공용 1), 이벤트 10")
	void seedCounts() {
		assertThat(count("SELECT COUNT(*) FROM building")).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM unit")).isEqualTo(4);
		assertThat(count("SELECT COUNT(*) FROM camera")).isEqualTo(2);
		assertThat(count("SELECT COUNT(*) FROM zone WHERE type = 'PRIVATE'")).isEqualTo(3);
		assertThat(count("SELECT COUNT(*) FROM zone WHERE type = 'COMMON'")).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM event")).isEqualTo(10);
		assertThat(count("SELECT COUNT(*) FROM event WHERE level = 'CAUTION'")).isPositive();
		assertThat(count("SELECT COUNT(*) FROM event WHERE level = 'SUSPECT'")).isPositive();
		// 응답·신고·판정 일부 포함
		assertThat(count("SELECT COUNT(*) FROM user_response")).isPositive();
		assertThat(count("SELECT COUNT(*) FROM fp_report WHERE status = 'PENDING'")).isPositive();
		assertThat(count("SELECT COUNT(*) FROM operator_verdict")).isPositive();
	}

	@Test
	@DisplayName("계정: 운영자 1명, 세대마다 대표 주민 1명 (D-09)")
	void accountsOnePerUnit() {
		assertThat(count("SELECT COUNT(*) FROM users WHERE role = 'OPERATOR'")).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM users WHERE role = 'RESIDENT'")).isEqualTo(4);
		// 주민이 없는 세대, 주민이 2명 이상인 세대가 없다
		assertThat(count("""
				SELECT COUNT(*) FROM unit un
				WHERE (SELECT COUNT(*) FROM users us WHERE us.unit_id = un.id) <> 1
				""")).isZero();
	}

	@Test
	@DisplayName("영역: 전용 영역은 세대 1개에 매핑, 공용 영역은 매핑 없음, 카메라 하나는 한 세대만 (D-04, A1)")
	void zoneMappings() {
		// 공용 영역은 세대와 매핑하지 않음 (D-04)
		assertThat(count("""
				SELECT COUNT(*) FROM zone_unit zu JOIN zone z ON z.id = zu.zone_id WHERE z.type = 'COMMON'
				""")).isZero();
		// 세대 전용 영역은 정확히 한 세대에 매핑
		assertThat(count("""
				SELECT COUNT(*) FROM zone z
				WHERE z.type = 'PRIVATE' AND (SELECT COUNT(*) FROM zone_unit zu WHERE zu.zone_id = z.id) <> 1
				""")).isZero();
		// 카메라 하나는 한 집 앞만 찍음 → 한 카메라의 전용 영역은 모두 같은 세대 (tables.md 1.1 A1)
		assertThat(count("""
				SELECT COUNT(*) FROM (
				    SELECT z.camera_id FROM zone z JOIN zone_unit zu ON zu.zone_id = z.id
				    GROUP BY z.camera_id HAVING COUNT(DISTINCT zu.unit_id) > 1
				) t
				""")).isZero();
	}

	@Test
	@DisplayName("cam-01은 시연 영상(COM-5 P1) 기준 화면 전체 + 도어락 (0.34, 0.38), 공동현관은 cam-02 (V1.3)")
	void cam01MatchesDemoVideo() {
		Zone door = this.em.find(Zone.class, "zone-201-door");
		assertThat(door.getCamera().getId()).isEqualTo("cam-01");
		assertThat(door.getType()).isEqualTo(ZoneType.PRIVATE);
		assertThat(door.getRect().getX()).isEqualByComparingTo("0");
		assertThat(door.getRect().getY()).isEqualByComparingTo("0");
		assertThat(door.getRect().getWidth()).isEqualByComparingTo("1");
		assertThat(door.getRect().getHeight()).isEqualByComparingTo("1");
		assertThat(door.getDoorLockPoint().getX()).isEqualByComparingTo("0.34");
		assertThat(door.getDoorLockPoint().getY()).isEqualByComparingTo("0.38");
		assertThat(count("SELECT COUNT(*) FROM zone WHERE camera_id = 'cam-01'")).isEqualTo(1);

		// 좌표는 V1.1 그대로, 카메라만 옮김. 지난 샘플 이벤트(e...010)의 camera_id는 그 시점 기록이라 cam-01 그대로
		Zone entrance = this.em.find(Zone.class, "zone-common-entrance");
		assertThat(entrance.getCamera().getId()).isEqualTo("cam-02");
		assertThat(entrance.getType()).isEqualTo(ZoneType.COMMON);
		assertThat(entrance.getRect().getX()).isEqualByComparingTo(new BigDecimal("0.05"));
		assertThat(entrance.getDoorLockPoint().getX()).isEqualByComparingTo("0.21");
	}

	@Test
	@DisplayName("세대 전용 영역은 모두 도어락 위치가 있다 (D-16)")
	void privateZonesHaveDoorLock() {
		List<Zone> privateZones = this.em
			.createQuery("select z from Zone z where z.type = :type", Zone.class)
			.setParameter("type", ZoneType.PRIVATE)
			.getResultList();

		assertThat(privateZones).hasSize(3).allSatisfy(z -> assertThat(z.getDoorLockPoint()).isNotNull());
	}

	@Test
	@DisplayName("시드 계정으로 실제 DB에서 로그인된다 (주민은 세대 id, 운영자는 null)")
	void loginWithSeedAccounts() {
		LoginResponse resident = this.authService.login(new LoginRequest("resident201", SEED_PASSWORD));
		assertThat(resident.user().role()).isEqualTo(Role.RESIDENT);
		assertThat(resident.user().unitId()).isNotNull();
		assertThat(resident.accessToken()).isNotBlank();

		LoginResponse operator = this.authService.login(new LoginRequest("operator01", SEED_PASSWORD));
		assertThat(operator.user().role()).isEqualTo(Role.OPERATOR);
		assertThat(operator.user().unitId()).isNull();

		// /api/me가 쓰는 조회: 세대·건물까지 함께 읽힌다
		User loaded = this.userRepository.findWithUnitById(resident.user().userId()).orElseThrow();
		assertThat(loaded.getUnit().getName()).isEqualTo("201호");
		assertThat(loaded.getUnit().getBuilding().getName()).isEqualTo("샘플빌라");
	}

	@Test
	@DisplayName("201호 주민이 볼 이벤트(zone_unit 경유)에는 공용 영역 이벤트가 없다 (D-04, D-05)")
	void residentEventsExcludeCommonZone() {
		List<Event> events = this.em.createQuery("""
				select e from Event e
				where e.zone.id in (select zu.zone.id from ZoneUnit zu where zu.unit.name = :unitName)
				order by e.startedAt desc
				""", Event.class).setParameter("unitName", "201호").getResultList();

		assertThat(events).hasSize(6)
			.allSatisfy(e -> assertThat(e.getZone().getType()).isEqualTo(ZoneType.PRIVATE));
		assertThat(events).extracting(Event::getLevel).contains(EventLevel.CAUTION, EventLevel.SUSPECT);
	}

	@Test
	@DisplayName("주의(CAUTION) 이벤트의 행동은 contracts 4장 기본 등급에 맞춰 LOITERING이다")
	void cautionEventsAreLoitering() {
		assertThat(count("SELECT COUNT(*) FROM event WHERE level = 'CAUTION'")).isEqualTo(3);
		assertThat(count("SELECT COUNT(*) FROM event WHERE level = 'CAUTION' AND action <> 'LOITERING'")).isZero();
	}

	@Test
	@DisplayName("응답 이력: 같은 이벤트에서 id가 가장 큰 행이 현재 응답이다 (D-06)")
	void latestResponseIsCurrent() {
		List<UserResponse> history = this.em.createQuery("""
				select r from UserResponse r where r.event.id = :eventId order by r.id desc
				""", UserResponse.class)
			.setParameter("eventId", "e0000000-0000-4000-8000-000000000005")
			.getResultList();

		assertThat(history).extracting(UserResponse::getResponse)
			.containsExactly(ResponseType.NORMAL, ResponseType.UNSURE);
	}

	@Test
	@DisplayName("클립 상태 3종(준비 중·재생 가능·보관 만료)이 모두 있다 (contracts 3.3, D-11)")
	void clipStatusesCovered() {
		List<Event> events = this.em.createQuery("select e from Event e", Event.class).getResultList();

		assertThat(events).extracting(Event::getClipStatus)
			.contains(ClipStatus.PREPARING, ClipStatus.READY, ClipStatus.EXPIRED);
	}

}
