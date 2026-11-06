package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;

import com.villaguard.common.web.PageResponse;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.FpReport;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UserResponse;
import com.villaguard.event.VerdictType;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.UnitRef;
import com.villaguard.user.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A08 신고 목록 (openapi listReports). 샘플 시드: 신고 1(이벤트 04, PENDING), 신고 2(이벤트 05, REVIEWED + 판정).
 * 각 테스트는 롤백된다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class OperatorReportServiceDbTest extends MySqlTestSupport {

	@Autowired
	private OperatorReportService service;

	@Autowired
	private EntityManager em;

	@Test
	@DisplayName("기본은 검토 대기(PENDING): 신고·이벤트·대상 세대·신고자가 openapi 예시 칸대로 채워진다")
	void pendingByDefault() {
		PageResponse<ReportListItem> page = this.service.list(null, 0, 20);

		assertThat(page.totalCount()).isEqualTo(1);
		assertThat(page.page()).isZero();
		assertThat(page.size()).isEqualTo(20);
		ReportListItem item = page.items().get(0);
		assertThat(item.reportId()).isEqualTo(1L);
		assertThat(item.eventId()).isEqualTo("e0000000-0000-4000-8000-000000000004");
		assertThat(item.cameraId()).isEqualTo("cam-01");
		assertThat(item.zoneId()).isEqualTo("zone-201-door");
		assertThat(item.zoneName()).isEqualTo("201호 현관");
		assertThat(item.units()).containsExactly(new UnitRef(2L, "201호"));
		assertThat(item.clipStatus()).isEqualTo(ClipStatus.READY);
		assertThat(item.reason()).isEqualTo(ReportReason.RESIDENT_ENTRY);
		assertThat(item.trainingConsent()).isTrue();
		assertThat(item.status()).isEqualTo(ReportStatus.PENDING);
		assertThat(item.reporterUserId()).isEqualTo(3L);
		assertThat(item.startedAt().getOffset().getTotalSeconds()).isEqualTo(9 * 3600);
		assertThat(item.verdict()).isNull();
	}

	@Test
	@DisplayName("검토 완료(REVIEWED)를 고르면 판정 값이 같이 나온다")
	void reviewed() {
		PageResponse<ReportListItem> page = this.service.list(ReportStatus.REVIEWED, 0, 20);

		assertThat(page.items()).singleElement().satisfies((item) -> {
			assertThat(item.eventId()).isEqualTo("e0000000-0000-4000-8000-000000000005");
			assertThat(item.detail()).isNull();
			assertThat(item.verdict()).isEqualTo(VerdictType.FALSE_POSITIVE);
		});
	}

	@Test
	@DisplayName("접수 시각이 오래된 신고부터, page·size로 나눠 준다")
	void oldestFirstAndPaging() {
		// 이벤트 01에 지금 시각 신고를 하나 더 만든다 (시드 신고 1은 하루 전)
		Event event = this.em.find(Event.class, "e0000000-0000-4000-8000-000000000001");
		User resident = this.em.find(User.class, 3L);
		UserResponse normal = new UserResponse(event, resident, ResponseType.NORMAL);
		this.em.persist(normal);
		this.em.persist(new FpReport(event, normal, ReportReason.OTHER, "고양이", false));
		this.em.flush();

		PageResponse<ReportListItem> all = this.service.list(null, 0, 20);
		assertThat(all.items()).extracting(ReportListItem::eventId)
			.containsExactly("e0000000-0000-4000-8000-000000000004", "e0000000-0000-4000-8000-000000000001");

		PageResponse<ReportListItem> second = this.service.list(null, 1, 1);
		assertThat(second.totalCount()).isEqualTo(2);
		assertThat(second.items()).extracting(ReportListItem::eventId)
			.containsExactly("e0000000-0000-4000-8000-000000000001");
	}

}
