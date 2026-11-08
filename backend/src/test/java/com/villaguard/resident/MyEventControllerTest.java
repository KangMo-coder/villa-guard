package com.villaguard.resident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.hasEntry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.web.PageResponse;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.VerdictType;
import com.villaguard.security.AuthUser;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;

/**
 * U03 GET /api/me/events 요청 값·권한·응답 형식. 조회 결과는 MyEventServiceDbTest.
 */
class MyEventControllerTest extends WebSecurityTestSupport {

	private static final String URL = "/api/me/events";

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private void expectBadRequest(String query) throws Exception {
		// 문자열 URL 템플릿은 %를 다시 인코딩하므로, 브라우저가 보내는 그대로 URI로 넘긴다
		this.mockMvc.perform(get(URI.create(URL + query)).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("필터 쿼리를 그대로 넘긴다: 여러 값은 쉼표, 시각의 +는 %2B (api-conventions 5장)")
	void filters() throws Exception {
		given(this.myEventService.list(any(), any(), anyInt(), anyInt()))
			.willReturn(new PageResponse<>(List.of(), 1, 10, 0));

		this.mockMvc
			.perform(get(URI.create(URL + "?from=2026-11-01T00:00:00%2B09:00&to=2026-11-03T00:00:00%2B09:00"
					+ "&level=SUSPECT,CAUTION&action=LOITERING,DOOR_TAMPERING&viewed=false&page=1&size=10"))
				.header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.page").value(1))
			.andExpect(jsonPath("$.size").value(10))
			.andExpect(jsonPath("$.total_count").value(0));

		ArgumentCaptor<MyEventFilter> filter = ArgumentCaptor.forClass(MyEventFilter.class);
		ArgumentCaptor<AuthUser> user = ArgumentCaptor.forClass(AuthUser.class);
		then(this.myEventService).should().list(filter.capture(), user.capture(), eq(1), eq(10));
		MyEventFilter f = filter.getValue();
		assertThat(f.from()).isEqualTo(OffsetDateTime.parse("2026-11-01T00:00:00+09:00"));
		assertThat(f.to()).isEqualTo(OffsetDateTime.parse("2026-11-03T00:00:00+09:00"));
		assertThat(f.levels()).containsExactly(EventLevel.SUSPECT, EventLevel.CAUTION);
		assertThat(f.actions()).containsExactly(EventAction.LOITERING, EventAction.DOOR_TAMPERING);
		assertThat(f.viewed()).isFalse();
		// 세대·열람 기준은 로그인한 주민 본인
		assertThat(user.getValue().userId()).isEqualTo(RESIDENT_ID);
	}

	@Test
	@DisplayName("Z·밀리초 시각도 받는다 (한국 시간 변환·밀리초 버림은 서비스)")
	void utcMillis() throws Exception {
		this.mockMvc
			.perform(get(URL + "?to=2026-11-02T13:14:05.900Z").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotEqualTo(400));

		ArgumentCaptor<MyEventFilter> filter = ArgumentCaptor.forClass(MyEventFilter.class);
		then(this.myEventService).should().list(filter.capture(), any(), eq(0), eq(20));
		assertThat(filter.getValue().to()).isEqualTo(OffsetDateTime.parse("2026-11-02T13:14:05.900Z"));
	}

	@Test
	@DisplayName("필터 없이: 모든 칸 null, page 0·size 20. 정렬 쿼리는 받지 않는다")
	void defaults() throws Exception {
		this.mockMvc
			.perform(get(URL + "?sort=startedAt,asc").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotEqualTo(400));

		ArgumentCaptor<MyEventFilter> filter = ArgumentCaptor.forClass(MyEventFilter.class);
		then(this.myEventService).should().list(filter.capture(), any(), eq(0), eq(20));
		assertThat(filter.getValue()).isEqualTo(new MyEventFilter(null, null, null, null, null));
	}

	@Test
	@DisplayName("level=·action=처럼 값을 비우면 필터 없음 (400이 아님)")
	void emptyLevelAndAction() throws Exception {
		this.mockMvc.perform(get(URL + "?level=&action=").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect((result) -> assertThat(result.getResponse().getStatus()).isNotEqualTo(400));

		ArgumentCaptor<MyEventFilter> filter = ArgumentCaptor.forClass(MyEventFilter.class);
		then(this.myEventService).should().list(filter.capture(), any(), eq(0), eq(20));
		// 서비스는 null·빈 목록을 모두 필터 없음으로 본다 (MyEventServiceDbTest)
		assertThat(filter.getValue().levels()).isNullOrEmpty();
		assertThat(filter.getValue().actions()).isNullOrEmpty();
	}

	@Test
	@DisplayName("응답 형식: snake_case, 값이 없어도 null로 포함, 시각은 +09:00")
	void responseShape() throws Exception {
		MyEventItem reviewed = new MyEventItem(EVENT_ID, OffsetDateTime.parse("2026-11-02T22:14:05+09:00"),
				"zone-201-door", "201호 현관", EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, true, true,
				ResponseType.NORMAL, ReportStatus.REVIEWED, VerdictType.FALSE_POSITIVE);
		MyEventItem fresh = new MyEventItem("3a7d1c4b-9e2f-4a8b-b1c6-5d0e7f2a9b34",
				OffsetDateTime.parse("2026-11-02T18:05:12+09:00"), "zone-201-door", "201호 현관", EventLevel.SUSPECT,
				EventAction.INTRUSION_ATTEMPT, false, false, null, null, null);
		given(this.myEventService.list(any(), any(), eq(0), eq(20)))
			.willReturn(new PageResponse<>(List.of(reviewed, fresh), 0, 20, 2));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total_count").value(2))
			.andExpect(jsonPath("$.items[0].event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.items[0].started_at").value("2026-11-02T22:14:05+09:00"))
			.andExpect(jsonPath("$.items[0].zone_id").value("zone-201-door"))
			.andExpect(jsonPath("$.items[0].zone_name").value("201호 현관"))
			.andExpect(jsonPath("$.items[0].level").value("SUSPECT"))
			.andExpect(jsonPath("$.items[0].action").value("INTRUSION_ATTEMPT"))
			.andExpect(jsonPath("$.items[0].viewed").value(true))
			.andExpect(jsonPath("$.items[0].confirmed").value(true))
			.andExpect(jsonPath("$.items[0].response").value("NORMAL"))
			.andExpect(jsonPath("$.items[0].report_status").value("REVIEWED"))
			.andExpect(jsonPath("$.items[0].verdict").value("FALSE_POSITIVE"))
			// 값이 null이어도 키는 있어야 한다 (api-conventions 4장)
			.andExpect(jsonPath("$.items[1]").value(allOf(hasEntry("response", null),
					hasEntry("report_status", null), hasEntry("verdict", null))));
	}

	@Test
	@DisplayName("page·size 범위를 벗어나면 400 + errors (page / size)")
	void badPaging() throws Exception {
		for (String query : List.of("?size=0", "?size=101")) {
			this.mockMvc.perform(get(URL + query).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].field").value("size"));
		}
		this.mockMvc.perform(get(URL + "?page=-1").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("page"));
		then(this.myEventService).should(never()).list(any(), any(), anyInt(), anyInt());
	}

	@Test
	@DisplayName("형식이 틀린 값은 400: 시각 형식·오프셋 없음, 모르는 등급·행동, 열람 여부, 숫자 아닌 page")
	void badValues() throws Exception {
		expectBadRequest("?from=2026-11-01");
		expectBadRequest("?from=2026-11-01T00:00:00");
		expectBadRequest("?level=HIGH");
		expectBadRequest("?level=SUSPECT,HIGH");
		expectBadRequest("?action=RUNNING");
		expectBadRequest("?viewed=abc");
		expectBadRequest("?page=one");
		then(this.myEventService).should(never()).list(any(), any(), anyInt(), anyInt());
	}

	@Test
	@DisplayName("운영자 403, 토큰 없음 401")
	void authorization() throws Exception {
		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mockMvc.perform(get(URL))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		then(this.myEventService).should(never()).list(any(), any(), anyInt(), anyInt());
	}

}
