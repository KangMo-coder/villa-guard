package com.villaguard.event;

import static com.villaguard.support.ResidentEventFixture.BASE;
import static com.villaguard.support.ResidentEventFixture.UNIT_A;
import static com.villaguard.support.ResidentEventFixture.UNIT_B;
import static com.villaguard.support.ResidentEventFixture.UNIT_C;
import static com.villaguard.support.ResidentEventFixture.USER_A1;
import static com.villaguard.support.ResidentEventFixture.USER_A2;
import static com.villaguard.support.ResidentEventFixture.USER_B;
import static com.villaguard.support.ResidentEventFixture.ZONE_A;
import static com.villaguard.support.ResidentEventFixture.ZONE_AB;
import static com.villaguard.support.ResidentEventFixture.id;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.villaguard.support.MySqlTestSupport;
import com.villaguard.support.ResidentEventFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 세대 기준 응답·신고·판정 상태 (D-06, D-07, D-08). U03 목록과 U04 상세가 같이 쓰는 기준이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class UnitEventStatusReaderDbTest extends MySqlTestSupport {

	@Autowired
	private UnitEventStatusReader reader;

	@Autowired
	private JdbcTemplate jdbc;

	private ResidentEventFixture fx;

	@BeforeEach
	void setUp() {
		this.fx = new ResidentEventFixture(this.jdbc).base();
		this.fx.event(id("01"), ZONE_A, BASE);
		this.fx.event(id("02"), ZONE_AB, BASE);
	}

	private UnitEventStatus read(long unitId, String eventId) {
		return this.reader.read(unitId, List.of(eventId)).get(eventId);
	}

	@Test
	@DisplayName("기록이 없으면 미확인·응답 없음·신고 없음이고, 넘긴 이벤트는 모두 결과에 들어 있다")
	void empty() {
		Map<String, UnitEventStatus> result = this.reader.read(UNIT_A, List.of(id("01"), id("02")));

		assertThat(result).containsOnlyKeys(id("01"), id("02"));
		UnitEventStatus status = result.get(id("01"));
		assertThat(status.confirmed()).isFalse();
		assertThat(status.response()).isNull();
		assertThat(status.reportStatus()).isNull();
		assertThat(status.responseLocked()).isFalse();
		assertThat(status.visibleVerdictType()).isNull();
		assertThat(this.reader.read(UNIT_A, List.of())).isEmpty();
	}

	@Test
	@DisplayName("여러 이벤트를 한 번에 읽어도 이벤트마다 값이 섞이지 않는다 (응답만 / 신고·판정)")
	void batchNotMixed() {
		this.fx.response(id("01"), USER_A1, "SUSPICIOUS");
		this.fx.report(id("02"), USER_A1, "REVIEWED").verdict(id("02"), "FALSE_POSITIVE");

		Map<String, UnitEventStatus> result = this.reader.read(UNIT_A, List.of(id("01"), id("02")));

		UnitEventStatus answered = result.get(id("01"));
		assertThat(answered.confirmed()).isTrue();
		assertThat(answered.response()).isEqualTo(ResponseType.SUSPICIOUS);
		assertThat(answered.reportStatus()).isNull();
		assertThat(answered.responseLocked()).isFalse();
		assertThat(answered.verdict()).isNull();
		assertThat(answered.visibleVerdictType()).isNull();

		UnitEventStatus reported = result.get(id("02"));
		assertThat(reported.confirmed()).isTrue();
		assertThat(reported.response()).isEqualTo(ResponseType.NORMAL);
		assertThat(reported.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
		assertThat(reported.responseLocked()).isTrue();
		assertThat(reported.visibleVerdictType()).isEqualTo(VerdictType.FALSE_POSITIVE);
	}

	@Test
	@DisplayName("응답을 바꾸면 가장 최근 응답이 현재 응답")
	void latestResponse() {
		this.fx.response(id("01"), USER_A1, "UNSURE");
		this.fx.response(id("01"), USER_A1, "SUSPICIOUS");

		UnitEventStatus status = read(UNIT_A, id("01"));
		assertThat(status.confirmed()).isTrue();
		assertThat(status.response()).isEqualTo(ResponseType.SUSPICIOUS);
	}

	@Test
	@DisplayName("같은 세대 사용자가 여럿이면 그 세대 사용자들의 가장 최근 응답 (D-06 세대 단위)")
	void sameUnitUsers() {
		this.fx.response(id("01"), USER_A1, "UNSURE");
		this.fx.response(id("01"), USER_A2, "SUSPICIOUS");

		UnitEventStatus status = read(UNIT_A, id("01"));
		assertThat(status.response()).isEqualTo(ResponseType.SUSPICIOUS);
		assertThat(status.currentResponse().getUser().getId()).isEqualTo(USER_A2);
	}

	@Test
	@DisplayName("여러 세대 영역: 다른 세대 응답은 섞이지 않는다 (더 나중에 응답해도)")
	void otherUnitResponseNotMixed() {
		this.fx.response(id("02"), USER_A1, "UNSURE");
		this.fx.response(id("02"), USER_B, "SUSPICIOUS");

		assertThat(read(UNIT_A, id("02")).response()).isEqualTo(ResponseType.UNSURE);
		assertThat(read(UNIT_B, id("02")).response()).isEqualTo(ResponseType.SUSPICIOUS);
		UnitEventStatus none = read(UNIT_C, id("02"));
		assertThat(none.confirmed()).isFalse();
		assertThat(none.response()).isNull();
	}

	@Test
	@DisplayName("신고 검토 대기: 신고 상태 PENDING, 응답 잠금, 판정은 없음")
	void reportPending() {
		this.fx.report(id("01"), USER_A1, "PENDING");

		UnitEventStatus status = read(UNIT_A, id("01"));
		assertThat(status.response()).isEqualTo(ResponseType.NORMAL);
		assertThat(status.reportStatus()).isEqualTo(ReportStatus.PENDING);
		assertThat(status.responseLocked()).isTrue();
		assertThat(status.visibleVerdictType()).isNull();
	}

	@Test
	@DisplayName("신고 검토 완료: 신고 상태 REVIEWED와 판정이 보인다")
	void reportReviewed() {
		this.fx.report(id("01"), USER_A1, "REVIEWED").verdict(id("01"), "FALSE_POSITIVE");

		UnitEventStatus status = read(UNIT_A, id("01"));
		assertThat(status.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
		assertThat(status.visibleVerdictType()).isEqualTo(VerdictType.FALSE_POSITIVE);
	}

	@Test
	@DisplayName("신고 없이 운영자가 판정한 이벤트: 주민에게는 판정이 보이지 않는다 (D-06)")
	void verdictWithoutReport() {
		this.fx.verdict(id("01"), "TRUE_POSITIVE");

		UnitEventStatus status = read(UNIT_A, id("01"));
		assertThat(status.verdict()).isNotNull();
		assertThat(status.visibleVerdictType()).isNull();
		assertThat(status.reportStatus()).isNull();
	}

	@Test
	@DisplayName("여러 세대 영역에서 다른 세대가 신고: 신고·판정은 이벤트 단위로 보이고, 우리 세대는 미확인으로 남는다")
	void otherUnitReported() {
		this.fx.report(id("02"), USER_B, "REVIEWED").verdict(id("02"), "FALSE_POSITIVE");

		UnitEventStatus status = read(UNIT_A, id("02"));
		assertThat(status.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
		assertThat(status.visibleVerdictType()).isEqualTo(VerdictType.FALSE_POSITIVE);
		assertThat(status.responseLocked()).isTrue();
		assertThat(status.confirmed()).isFalse();
		assertThat(status.response()).isNull();
	}

}
