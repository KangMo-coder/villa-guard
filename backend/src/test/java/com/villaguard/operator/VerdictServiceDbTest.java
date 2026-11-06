package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.VerdictType;
import com.villaguard.security.AuthUser;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.Role;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 판정 저장 (D-06, tables.md 1.2). 샘플 시드(V1.2)의 이벤트를 쓰고 각 테스트는 롤백된다.
 * <ul>
 * <li>04: 신고 PENDING, 판정 없음 → 판정하면 신고가 REVIEWED</li>
 * <li>01: 신고·판정 없음 → A07 일반 판정, report_status null</li>
 * <li>05: 이미 판정 FALSE_POSITIVE → 409</li>
 * </ul>
 * 동시 요청은 커밋이 필요해서 {@link VerdictConcurrencyDbTest}에서 따로 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class VerdictServiceDbTest extends MySqlTestSupport {

	static final AuthUser OPERATOR = new AuthUser(1L, Role.OPERATOR, null);

	private static final String REPORTED = "e0000000-0000-4000-8000-000000000004";

	private static final String NOT_REPORTED = "e0000000-0000-4000-8000-000000000001";

	private static final String ALREADY_JUDGED = "e0000000-0000-4000-8000-000000000005";

	@Autowired
	private VerdictService verdictService;

	@Autowired
	private EntityManager em;

	@Autowired
	private JdbcTemplate jdbc;

	private String reportStatus(String eventId) {
		this.em.flush();
		return this.jdbc.queryForObject("SELECT status FROM fp_report WHERE event_id = ?", String.class, eventId);
	}

	@Test
	@DisplayName("신고 건 판정: 판정 저장과 신고 REVIEWED가 한 번에 반영되고 응답에 담긴다")
	void reportedEvent() {
		assertThat(reportStatus(REPORTED)).isEqualTo("PENDING");

		VerdictResult result = this.verdictService.create(REPORTED, OPERATOR,
				new VerdictRequest(VerdictType.FALSE_POSITIVE, "  가족이 귀가하는 장면. 열쇠로 문을 엶  "));

		assertThat(result.eventId()).isEqualTo(REPORTED);
		assertThat(result.reportStatus()).isEqualTo(ReportStatus.REVIEWED);
		assertThat(result.verdict().verdict()).isEqualTo(VerdictType.FALSE_POSITIVE);
		// 앞뒤 공백만 정리해서 저장
		assertThat(result.verdict().note()).isEqualTo("가족이 귀가하는 장면. 열쇠로 문을 엶");
		assertThat(result.verdict().operatorId()).isEqualTo(1L);
		assertThat(result.verdict().createdAt()).isNotNull();
		assertThat(result.verdict().createdAt().getOffset().getTotalSeconds()).isEqualTo(9 * 3600);

		assertThat(reportStatus(REPORTED)).isEqualTo("REVIEWED");
		assertThat(this.jdbc.queryForObject("SELECT COUNT(*) FROM operator_verdict WHERE event_id = ?", Integer.class,
				REPORTED))
			.isEqualTo(1);
	}

	@Test
	@DisplayName("신고 없는 이벤트(A07 일반 판정): 판정만 저장, report_status는 null")
	void eventWithoutReport() {
		VerdictResult result = this.verdictService.create(NOT_REPORTED, OPERATOR,
				new VerdictRequest(VerdictType.TRUE_POSITIVE, "손잡이를 여러 번 당김"));

		assertThat(result.reportStatus()).isNull();
		assertThat(result.verdict().verdict()).isEqualTo(VerdictType.TRUE_POSITIVE);
	}

	@Test
	@DisplayName("같은 이벤트에 두 번째 판정: 409 VERDICT_ALREADY_EXISTS (저장 후 잠김)")
	void secondVerdict() {
		this.verdictService.create(REPORTED, OPERATOR, new VerdictRequest(VerdictType.FALSE_POSITIVE, "첫 판정"));

		assertThatThrownBy(() -> this.verdictService.create(REPORTED, OPERATOR,
				new VerdictRequest(VerdictType.TRUE_POSITIVE, "다시 판정")))
			.isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.VERDICT_ALREADY_EXISTS);
	}

	@Test
	@DisplayName("시드에서 이미 판정한 이벤트: 409, 기존 판정은 그대로")
	void alreadyJudgedInSeed() {
		assertThatThrownBy(() -> this.verdictService.create(ALREADY_JUDGED, OPERATOR,
				new VerdictRequest(VerdictType.TRUE_POSITIVE, "다시 판정")))
			.isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.VERDICT_ALREADY_EXISTS);
		assertThat(this.jdbc.queryForObject("SELECT verdict FROM operator_verdict WHERE event_id = ?", String.class,
				ALREADY_JUDGED))
			.isEqualTo("FALSE_POSITIVE");
	}

	@Test
	@DisplayName("없는 이벤트: 404")
	void unknownEvent() {
		assertThatThrownBy(() -> this.verdictService.create("e0000000-0000-4000-8000-000000000999", OPERATOR,
				new VerdictRequest(VerdictType.INCONCLUSIVE, "근거")))
			.isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("판정자는 OPERATOR만 (tables.md 1.2): 주민이면 403, 저장하지 않음")
	void residentCannotJudge() {
		AuthUser resident = new AuthUser(3L, Role.RESIDENT, 2L);

		assertThatThrownBy(() -> this.verdictService.create(REPORTED, resident,
				new VerdictRequest(VerdictType.FALSE_POSITIVE, "근거")))
			.isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.FORBIDDEN);
		assertThat(reportStatus(REPORTED)).isEqualTo("PENDING");
	}

}
