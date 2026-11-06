package com.villaguard.operator;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.web.PageResponse;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.support.WebSecurityTestSupport;
import com.villaguard.user.UnitRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/**
 * GET /api/operator/reports 요청 값·권한·응답 형식 (openapi listReports).
 * 실제 조회(기본 PENDING, 오래된 순)는 OperatorReportServiceDbTest에서 확인한다.
 */
class OperatorReportControllerTest extends WebSecurityTestSupport {

	private static final String URL = "/api/operator/reports";

	@Test
	@DisplayName("기본 요청: status 생략(null → PENDING), page 0, size 20으로 서비스 호출. 응답은 items·page·size·total_count")
	void defaults() throws Exception {
		ReportListItem item = new ReportListItem(1L, "e0000000-0000-4000-8000-000000000004", "cam-01",
				"zone-201-door", "201호 현관", List.of(new UnitRef(2L, "201호")), EventLevel.SUSPECT,
				EventAction.INTRUSION_ATTEMPT, OffsetDateTime.parse("2026-11-02T22:14:05+09:00"), ClipStatus.READY,
				ReportReason.RESIDENT_ENTRY, null, true, ReportStatus.PENDING, RESIDENT_ID,
				OffsetDateTime.parse("2026-11-02T22:20:11+09:00"), null);
		given(this.operatorReportService.list(null, 0, 20)).willReturn(new PageResponse<>(List.of(item), 0, 20, 1));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items", hasSize(1)))
			.andExpect(jsonPath("$.page").value(0))
			.andExpect(jsonPath("$.size").value(20))
			.andExpect(jsonPath("$.total_count").value(1))
			.andExpect(jsonPath("$.items[0].report_id").value(1))
			.andExpect(jsonPath("$.items[0].units[0].unit_id").value(2))
			.andExpect(jsonPath("$.items[0].units[0].name").value("201호"))
			.andExpect(jsonPath("$.items[0].started_at").value("2026-11-02T22:14:05+09:00"))
			.andExpect(jsonPath("$.items[0].clip_status").value("READY"))
			.andExpect(jsonPath("$.items[0].training_consent").value(true))
			.andExpect(jsonPath("$.items[0].reporter_user_id").value(RESIDENT_ID))
			// 값이 없는 칸도 null로 나감 (api-conventions 4장)
			.andExpect(jsonPath("$.items[0].detail").value(nullValue()))
			.andExpect(jsonPath("$.items[0].verdict").value(nullValue()));
	}

	@Test
	@DisplayName("status·page·size를 넘기면 그대로 서비스에 전달")
	void params() throws Exception {
		given(this.operatorReportService.list(ReportStatus.REVIEWED, 2, 5))
			.willReturn(new PageResponse<>(List.of(), 2, 5, 0));

		this.mockMvc
			.perform(get(URL + "?status=REVIEWED&page=2&size=5").header(HttpHeaders.AUTHORIZATION,
					bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items", hasSize(0)))
			.andExpect(jsonPath("$.page").value(2));
	}

	@Test
	@DisplayName("page < 0, size가 1~100 밖이면 400 (errors[].field = page / size)")
	void pageOutOfRange() throws Exception {
		this.mockMvc.perform(get(URL + "?page=-1&size=101").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors", hasSize(2)))
			.andExpect(jsonPath("$.errors[0].field").value("page"))
			.andExpect(jsonPath("$.errors[1].field").value("size"));
		this.mockMvc.perform(get(URL + "?size=0").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("size"));
		then(this.operatorReportService).should(never()).list(any(), anyInt(), anyInt());
	}

	@Test
	@DisplayName("없는 status 값이면 400")
	void unknownStatus() throws Exception {
		this.mockMvc.perform(get(URL + "?status=DONE").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("주민이 신고 목록을 호출하면 403")
	void residentForbidden() throws Exception {
		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
	}

}
