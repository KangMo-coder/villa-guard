package com.villaguard.support;

import java.time.LocalDateTime;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 주민 이벤트 목록(U03)·세대 기준 상태 테스트용 데이터. 샘플 시드와 겹치지 않게 별도 건물에 넣는다.
 * 각 테스트는 @Transactional로 롤백된다.
 *
 * <pre>
 * 세대: 301호(901) 사용자 9001·9002 / 302호(902) 사용자 9003 / 303호(903) 사용자 9004
 * 영역: zone-t-a → 301호, zone-t-ab → 301호·302호(여러 세대), zone-t-c → 303호,
 *       zone-t-common(공용), zone-t-common-bad(공용인데 301호 매핑이 잘못 들어감)
 * </pre>
 */
public final class ResidentEventFixture {

	public static final long UNIT_A = 901L;

	public static final long UNIT_B = 902L;

	public static final long UNIT_C = 903L;

	/** 301호 사용자 */
	public static final long USER_A1 = 9001L;

	/** 301호의 두 번째 사용자 (D-09 세대 1 : 사용자 N) */
	public static final long USER_A2 = 9002L;

	/** 302호 사용자 */
	public static final long USER_B = 9003L;

	/** 303호 사용자 */
	public static final long USER_C = 9004L;

	/** 시드 운영자 */
	public static final long OPERATOR = 1L;

	public static final String ZONE_A = "zone-t-a";

	public static final String ZONE_AB = "zone-t-ab";

	public static final String ZONE_C = "zone-t-c";

	public static final String ZONE_COMMON = "zone-t-common";

	public static final String ZONE_COMMON_BAD = "zone-t-common-bad";

	/** 시각 기준 (한국 시간) */
	public static final LocalDateTime BASE = LocalDateTime.of(2026, 10, 1, 12, 0, 0);

	/** 시드와 같은 BCrypt 값. 로그인하지 않으므로 의미 없음 */
	private static final String HASH = "$2a$10$Or.v1FKa88PvYcP0pawScukwsPUp0dEYKPCTOgVLeg8PNrRtHIevu";

	private final JdbcTemplate jdbc;

	public ResidentEventFixture(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 이벤트 id. 두 자리 번호로 만든다 */
	public static String id(String nn) {
		return "f0000000-0000-4000-8000-0000000000" + nn;
	}

	/** 건물·세대·사용자·카메라·영역·매핑을 넣는다 */
	public ResidentEventFixture base() {
		this.jdbc.update("INSERT INTO building (id, name) VALUES (90, '테스트빌라')");
		this.jdbc.update("INSERT INTO unit (id, building_id, name) VALUES (901, 90, '301호'), (902, 90, '302호'), "
				+ "(903, 90, '303호')");
		this.jdbc.update("INSERT INTO users (id, unit_id, role, login_id, password_hash) VALUES "
				+ "(9001, 901, 'RESIDENT', 't-resident301', ?), (9002, 901, 'RESIDENT', 't-resident301b', ?), "
				+ "(9003, 902, 'RESIDENT', 't-resident302', ?), (9004, 903, 'RESIDENT', 't-resident303', ?)", HASH,
				HASH, HASH, HASH);
		this.jdbc.update("INSERT INTO camera (id, building_id, name, width, height) "
				+ "VALUES ('cam-t1', 90, '테스트 카메라', 1920, 1080)");
		privateZone(ZONE_A, "301호 현관");
		privateZone(ZONE_AB, "301·302호 복도");
		privateZone(ZONE_C, "303호 현관");
		commonZone(ZONE_COMMON, "공동현관");
		commonZone(ZONE_COMMON_BAD, "주차장");
		this.jdbc.update("INSERT INTO zone_unit (zone_id, unit_id) VALUES (?, 901), (?, 901), (?, 902), (?, 903), "
				+ "(?, 901)", ZONE_A, ZONE_AB, ZONE_AB, ZONE_C, ZONE_COMMON_BAD);
		return this;
	}

	private void privateZone(String zoneId, String name) {
		this.jdbc.update("INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height, "
				+ "door_lock_x, door_lock_y) VALUES (?, 'cam-t1', ?, 'PRIVATE', 0.1, 0.1, 0.2, 0.2, 0.15, 0.15)", zoneId,
				name);
	}

	private void commonZone(String zoneId, String name) {
		this.jdbc.update("INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height) "
				+ "VALUES (?, 'cam-t1', ?, 'COMMON', 0.5, 0.5, 0.2, 0.2)", zoneId, name);
	}

	public ResidentEventFixture event(String eventId, String zoneId, String level, String action,
			LocalDateTime startedAt) {
		this.jdbc.update("INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, "
				+ "model_version) VALUES (?, 'cam-t1', ?, ?, ?, ?, 0.900, 'test')", eventId, zoneId, level, action,
				startedAt);
		return this;
	}

	/** SUSPECT·INTRUSION_ATTEMPT 이벤트 */
	public ResidentEventFixture event(String eventId, String zoneId, LocalDateTime startedAt) {
		return event(eventId, zoneId, "SUSPECT", "INTRUSION_ATTEMPT", startedAt);
	}

	/** 응답을 넣고 id를 돌려준다. 나중에 넣을수록 id가 크다 (현재 응답 기준) */
	public long response(String eventId, long userId, String response) {
		this.jdbc.update("INSERT INTO user_response (event_id, user_id, response, created_at) VALUES (?, ?, ?, ?)",
				eventId, userId, response, BASE);
		return this.jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
	}

	/** NORMAL 응답과 오탐 신고를 함께 넣는다 (D-06) */
	public ResidentEventFixture report(String eventId, long userId, String status) {
		long responseId = response(eventId, userId, "NORMAL");
		this.jdbc.update("INSERT INTO fp_report (event_id, response_id, reason, status, created_at) "
				+ "VALUES (?, ?, 'OTHER', ?, ?)", eventId, responseId, status, BASE);
		return this;
	}

	public ResidentEventFixture verdict(String eventId, String verdict) {
		this.jdbc.update("INSERT INTO operator_verdict (event_id, operator_id, verdict, note, created_at) "
				+ "VALUES (?, 1, ?, '근거', ?)", eventId, verdict, BASE);
		return this;
	}

	public ResidentEventFixture view(String eventId, long userId) {
		this.jdbc.update("INSERT INTO event_view (event_id, user_id, first_viewed_at, last_viewed_at) "
				+ "VALUES (?, ?, ?, ?)", eventId, userId, BASE, BASE);
		return this;
	}

}
