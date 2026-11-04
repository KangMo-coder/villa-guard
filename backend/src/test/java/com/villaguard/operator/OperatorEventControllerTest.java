package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventStatus;
import com.villaguard.security.AuthUser;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;

/**
 * A07 GET /api/operator/events, POST /api/operator/events/{event_id}/check 요청 값·권한·응답 형식.
 * 필터 결과는 OperatorEventServiceDbTest.
 */
class OperatorEventControllerTest extends WebSecurityTestSupport {

	private static final String URL = "/api/operator/events";

	@Test
	@DisplayName("필터 쿼리를 그대로 넘긴다: 여러 값은 쉼표, 시각의 +는 %2B (api-conventions 5장)")
	void filters() throws Exception {
		given(this.operatorEventService.list(any(), any(), anyInt(), anyInt()))
			.willReturn(new PageResponse<>(List.of(), 1, 10, 0));

		this.mockMvc
			// 문자열 URL 템플릿은 %를 다시 인코딩하므로, 브라우저가 보내는 그대로 URI로 넘긴다
			.perform(get(URI.create(URL + "?from=2026-11-01T00:00:00%2B09:00&to=2026-11-03T00:00:00%2B09:00"
					+ "&zone_type=PRIVATE&unit_id=2&level=SUSPECT,CAUTION&action=LOITERING&viewed=false&page=1&size=10"))
				.header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.page").value(1));

		ArgumentCaptor<OperatorEventFilter> filter = ArgumentCaptor.forClass(OperatorEventFilter.class);
		ArgumentCaptor<AuthUser> user = ArgumentCaptor.forClass(AuthUser.class);
		then(this.operatorEventService).should().list(filter.capture(), user.capture(), eq(1), eq(10));
		OperatorEventFilter f = filter.getValue();
		assertThat(f.from()).isEqualTo(OffsetDateTime.parse("2026-11-01T00:00:00+09:00"));
		assertThat(f.to()).isEqualTo(OffsetDateTime.parse("2026-11-03T00:00:00+09:00"));
		assertThat(f.zoneType()).isEqualTo(ZoneType.PRIVATE);
		assertThat(f.unitId()).isEqualTo(2L);
		assertThat(f.levels()).containsExactly(EventLevel.SUSPECT, EventLevel.CAUTION);
		assertThat(f.actions()).containsExactly(EventAction.LOITERING);
		assertThat(f.viewed()).isFalse();
		// 열람 여부는 로그인한 운영자 본인 기준
		assertThat(user.getValue().userId()).isEqualTo(OPERATOR_ID);
	}

	@Test
	@DisplayName("필터 없이: 모든 칸 null, 응답 항목 칸 (confidence·zone_type·units·네 가지 상태)")
	void noFilter() throws Exception {
		OperatorEventItem item = new OperatorEventItem("e0000000-0000-4000-8000-000000000010", "cam-01",
				"zone-common-entrance", "공동현관", ZoneType.COMMON, List.of(), EventLevel.SUSPECT,
				EventAction.INTRUSION_ATTEMPT, EventStatus.ENDED, OffsetDateTime.parse("2026-11-03T14:00:00+09:00"),
				OffsetDateTime.parse("2026-11-03T14:00:30+09:00"), new BigDecimal("0.889"), ClipStatus.READY, true,
				false, null, null, null, OffsetDateTime.parse("2026-11-03T14:20:00+09:00"));
		given(this.operatorEventService.list(any(), any(), eq(0), eq(20)))
			.willReturn(new PageResponse<>(List.of(item), 0, 20, 1));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].zone_type").value("COMMON"))
			.andExpect(jsonPath("$.items[0].units", hasSize(0)))
			.andExpect(jsonPath("$.items[0].confidence").value(0.889))
			.andExpect(jsonPath("$.items[0].viewed").value(true))
			.andExpect(jsonPath("$.items[0].confirmed").value(false))
			.andExpect(jsonPath("$.items[0].response").value(nullValue()))
			.andExpect(jsonPath("$.items[0].report_status").value(nullValue()))
			.andExpect(jsonPath("$.items[0].operator_checked_at").value("2026-11-03T14:20:00+09:00"));

		ArgumentCaptor<OperatorEventFilter> filter = ArgumentCaptor.forClass(OperatorEventFilter.class);
		then(this.operatorEventService).should().list(filter.capture(), any(), eq(0), eq(20));
		assertThat(filter.getValue()).isEqualTo(new OperatorEventFilter(null, null, null, null, null, null, null));
	}

	@Test
	@DisplayName("값이 틀린 필터는 400: 없는 등급, 시각 형식 오류, size 범위")
	void badFilters() throws Exception {
		this.mockMvc.perform(get(URL + "?level=HIGH").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		this.mockMvc.perform(get(URL + "?from=2026-11-01").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isBadRequest());
		this.mockMvc.perform(get(URL + "?size=500").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("size"));
		then(this.operatorEventService).should(never()).list(any(), any(), anyInt(), anyInt());
	}

	@Test
	@DisplayName("확인 처리: 200, 확인 시각·운영자")
	void check() throws Exception {
		String eventId = "e0000000-0000-4000-8000-000000000001";
		given(this.operatorEventService.check(eq(eventId), any())).willReturn(new OperatorEventService.CheckResult(
				eventId, OffsetDateTime.parse("2026-11-03T20:10:00+09:00"), OPERATOR_ID));

		this.mockMvc
			.perform(post(URL + "/" + eventId + "/check").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(eventId))
			.andExpect(jsonPath("$.operator_checked_at").value("2026-11-03T20:10:00+09:00"))
			.andExpect(jsonPath("$.operator_checked_by").value(OPERATOR_ID));
	}

	@Test
	@DisplayName("주민이 A07 API를 호출하면 403")
	void residentForbidden() throws Exception {
		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden());
		this.mockMvc
			.perform(post(URL + "/e0000000-0000-4000-8000-000000000001/check").header(HttpHeaders.AUTHORIZATION,
					bearer(this.resident)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
	}

}
