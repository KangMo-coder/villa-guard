package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ResponseType;
import com.villaguard.event.VerdictType;
import com.villaguard.operator.ExportService.ExportData;
import com.villaguard.support.MySqlTestSupport;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 내보내기 대상 조회 (BE-10, D-11, D-12). 샘플 시드(V1.2)를 쓰고 각 테스트는 롤백된다.
 * <ul>
 * <li>05: 판정 FALSE_POSITIVE(약 26시간 전), 신고 VISITOR_DELIVERY·학습 동의 안 함 → 클립 없음</li>
 * <li>07: 판정 TRUE_POSITIVE(약 4.5시간 전), 신고 없음 → 동의 false, 클립 없음</li>
 * <li>04: 신고 RESIDENT_ENTRY·학습 동의, 판정 없음 → 테스트에서 1시간 전 판정을 넣어 클립 포함을 확인</li>
 * <li>01 등 판정 없는 이벤트는 넣지 않는다</li>
 * </ul>
 * 시드 시각은 DB의 NOW() 기준이라, 조회 구간도 DB 시각을 읽어 정한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class ExportServiceDbTest extends MySqlTestSupport {

	private static final String CONSENTED = "e0000000-0000-4000-8000-000000000004";

	private static final String NO_CONSENT = "e0000000-0000-4000-8000-000000000005";

	private static final String NO_REPORT = "e0000000-0000-4000-8000-000000000007";

	@Autowired
	private ExportService exportService;

	@Autowired
	private EntityManager em;

	@Autowired
	private JdbcTemplate jdbc;

	private LocalDateTime dbNow;

	@BeforeEach
	void readDbNow() {
		this.dbNow = this.jdbc.queryForObject("SELECT NOW()", LocalDateTime.class);
	}

	private void judgeConsentedEventOneHourAgo() {
		this.jdbc.update("""
				INSERT INTO operator_verdict (event_id, operator_id, verdict, note, created_at)
				VALUES (?, 1, 'FALSE_POSITIVE', '가족이 귀가하는 장면. 열쇠로 문을 엶', NOW() - INTERVAL 1 HOUR)
				""", CONSENTED);
		this.em.clear();
	}

	private ExportData collect(LocalDateTime from, LocalDateTime to) {
		return this.exportService.collect(KstTime.toApi(from), KstTime.toApi(to));
	}

	private static ExportRecord row(ExportData data, String eventId) {
		return data.records().stream().filter((r) -> r.eventId().equals(eventId)).findFirst().orElseThrow();
	}

	@Test
	@DisplayName("판정 시각 순으로 판정한 이벤트만, 동의한 재생 가능 클립만 clip_file과 clipKeys에 들어간다")
	void collect() {
		judgeConsentedEventOneHourAgo();

		ExportData data = collect(this.dbNow.minusDays(3), this.dbNow.plusMinutes(1));

		assertThat(data.records()).extracting(ExportRecord::eventId).containsExactly(NO_CONSENT, NO_REPORT, CONSENTED);
		assertThat(data.clipKeys()).containsOnlyKeys(CONSENTED);
		assertThat(data.clipKey(CONSENTED)).isEqualTo("clips/" + CONSENTED + ".mp4");

		ExportRecord consented = row(data, CONSENTED);
		assertThat(consented.cameraId()).isEqualTo("cam-01");
		assertThat(consented.zoneId()).isEqualTo("zone-201-door");
		assertThat(consented.zoneType()).isEqualTo(ZoneType.PRIVATE);
		assertThat(consented.rect()).isNotNull();
		assertThat(consented.cameraWidth()).isPositive();
		assertThat(consented.cameraHeight()).isPositive();
		assertThat(consented.clipFile()).isEqualTo("clips/" + CONSENTED + ".mp4");
		assertThat(consented.clipStartedAt()).isNotNull();
		assertThat(consented.clipEndedAt()).isNotNull();
		assertThat(consented.userResponse()).isEqualTo(ResponseType.NORMAL);
		assertThat(consented.reportReason()).isEqualTo(ReportReason.RESIDENT_ENTRY);
		assertThat(consented.reportMemo()).isEqualTo("가족이 귀가하는 장면이에요");
		assertThat(consented.trainingConsent()).isTrue();
		assertThat(consented.operatorDecision()).isEqualTo(VerdictType.FALSE_POSITIVE);
		assertThat(consented.decisionBasis()).isEqualTo("가족이 귀가하는 장면. 열쇠로 문을 엶");
		assertThat(consented.reviewedAt().getOffset().getTotalSeconds()).isEqualTo(9 * 3600);

		// 동의하지 않은 신고: 클립 칸은 비고, 현재 응답은 바꾼 뒤의 값(UNSURE → NORMAL)
		ExportRecord noConsent = row(data, NO_CONSENT);
		assertThat(noConsent.clipFile()).isNull();
		assertThat(noConsent.clipStartedAt()).isNull();
		assertThat(noConsent.clipEndedAt()).isNull();
		assertThat(noConsent.trainingConsent()).isFalse();
		assertThat(noConsent.reportReason()).isEqualTo(ReportReason.VISITOR_DELIVERY);
		assertThat(noConsent.reportMemo()).isNull();
		assertThat(noConsent.userResponse()).isEqualTo(ResponseType.NORMAL);
		assertThat(noConsent.decisionBasis()).isEqualTo("택배를 문 앞에 두고 바로 떠남");

		// 신고 없는 판정(A07): 동의 false, 신고 칸 null
		ExportRecord noReport = row(data, NO_REPORT);
		assertThat(noReport.trainingConsent()).isFalse();
		assertThat(noReport.reportReason()).isNull();
		assertThat(noReport.reportMemo()).isNull();
		assertThat(noReport.clipFile()).isNull();
		assertThat(noReport.userResponse()).isEqualTo(ResponseType.SUSPICIOUS);
		assertThat(noReport.operatorDecision()).isEqualTo(VerdictType.TRUE_POSITIVE);
	}

	@Test
	@DisplayName("동의했어도 클립이 30일 삭제됐으면(EXPIRED) 클립을 넣지 않는다")
	void expiredClip() {
		judgeConsentedEventOneHourAgo();
		this.jdbc.update("UPDATE event SET clip_deleted_at = NOW() WHERE id = ?", CONSENTED);
		this.em.clear();

		ExportData data = collect(this.dbNow.minusDays(3), this.dbNow.plusMinutes(1));

		assertThat(data.clipKeys()).isEmpty();
		ExportRecord consented = row(data, CONSENTED);
		assertThat(consented.trainingConsent()).isTrue();
		assertThat(consented.clipFile()).isNull();
	}

	@Test
	@DisplayName("구간은 판정 시각 기준 from 이상 to 미만")
	void range() {
		judgeConsentedEventOneHourAgo();

		// 05(약 26시간 전)만 들어가고, 07(약 4.5시간 전)·04(1시간 전)는 빠지는 구간
		ExportData data = collect(this.dbNow.minusDays(3), this.dbNow.minusHours(6));
		assertThat(data.records()).extracting(ExportRecord::eventId).containsExactly(NO_CONSENT);

		// to와 판정 시각이 같으면 빠지고, from과 같으면 들어간다
		LocalDateTime judgedAt = this.jdbc.queryForObject(
				"SELECT created_at FROM operator_verdict WHERE event_id = ?", LocalDateTime.class, CONSENTED);
		assertThat(collect(this.dbNow.minusDays(3), judgedAt).records()).extracting(ExportRecord::eventId)
			.doesNotContain(CONSENTED);
		assertThat(collect(judgedAt, this.dbNow.plusMinutes(1)).records()).extracting(ExportRecord::eventId)
			.containsExactly(CONSENTED);
	}

	@Test
	@DisplayName("대상이 없으면 빈 결과")
	void none() {
		ExportData data = collect(this.dbNow.plusDays(1), this.dbNow.plusDays(2));

		assertThat(data.records()).isEmpty();
		assertThat(data.clipKeys()).isEmpty();
	}

	@Test
	@DisplayName("from이 to와 같거나 늦으면 400 INVALID_REQUEST (errors[].field = to)")
	void fromNotBeforeTo() {
		OffsetDateTime at = OffsetDateTime.parse("2026-11-10T00:00:00+09:00");
		for (OffsetDateTime to : List.of(at, at.minusSeconds(1))) {
			assertThatThrownBy(() -> this.exportService.collect(at, to)).isInstanceOf(ApiException.class)
				.satisfies((e) -> {
					ApiException api = (ApiException) e;
					assertThat(api.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
					assertThat(api.getErrors()).extracting((f) -> f.field()).containsExactly("to");
				});
		}
	}

}
