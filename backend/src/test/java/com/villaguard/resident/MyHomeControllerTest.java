package com.villaguard.resident;

import static org.hamcrest.Matchers.aMapWithSize;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.VerdictType;
import com.villaguard.resident.MyHomeResponse.LatestReview;
import com.villaguard.security.AuthUser;
import com.villaguard.support.WebSecurityTestSupport;
import com.villaguard.telegram.TelegramLinkStatus;
import com.villaguard.user.MeResponse.UnitInfo;
import com.villaguard.user.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;

/**
 * U02 GET /api/me/home 권한·응답 형식. 값 계산은 MyHomeServiceDbTest.
 */
class MyHomeControllerTest extends WebSecurityTestSupport {

	private static final String URL = "/api/me/home";

	private static final String EVENT_ID = "3a7d1c4b-9e2f-4a8b-b1c6-5d0e7f2a9b34";

	private static final String REVIEWED_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final UnitInfo UNIT = new UnitInfo(UNIT_ID, "201호", BUILDING_ID, "샘플빌라");

	@Test
	@DisplayName("응답 형식: snake_case, 시각은 +09:00, 로그인한 주민으로 조회한다")
	void responseShape() throws Exception {
		MyEventItem event = new MyEventItem(EVENT_ID, OffsetDateTime.parse("2026-12-13T22:14:05+09:00"),
				"zone-201-door", "201호 현관", EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, false, false, null,
				null, null);
		LatestReview review = new LatestReview(REVIEWED_ID, OffsetDateTime.parse("2026-12-12T18:05:12+09:00"),
				"201호 현관", VerdictType.FALSE_POSITIVE, OffsetDateTime.parse("2026-12-13T09:05:00+09:00"));
		given(this.myHomeService.get(new AuthUser(RESIDENT_ID, Role.RESIDENT, UNIT_ID)))
			.willReturn(new MyHomeResponse(UNIT, 3, List.of(event), review,
					TelegramLinkStatus.linked(LocalDateTime.of(2026, 12, 10, 21, 0, 0)), List.of(event)));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$").value(aMapWithSize(6)))
			.andExpect(jsonPath("$.unit.unit_id").value(UNIT_ID))
			.andExpect(jsonPath("$.unit.name").value("201호"))
			.andExpect(jsonPath("$.unit.building_id").value(BUILDING_ID))
			.andExpect(jsonPath("$.unit.building_name").value("샘플빌라"))
			.andExpect(jsonPath("$.unconfirmed_count").value(3))
			.andExpect(jsonPath("$.unanswered_events[0].event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.recent_events").value(hasSize(1)))
			.andExpect(jsonPath("$.recent_events[0].event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.recent_events[0].started_at").value("2026-12-13T22:14:05+09:00"))
			.andExpect(jsonPath("$.recent_events[0]").value(hasEntry("report_status", null)))
			.andExpect(jsonPath("$.latest_review.event_id").value(REVIEWED_ID))
			.andExpect(jsonPath("$.latest_review.started_at").value("2026-12-12T18:05:12+09:00"))
			.andExpect(jsonPath("$.latest_review.zone_name").value("201호 현관"))
			.andExpect(jsonPath("$.latest_review.verdict").value("FALSE_POSITIVE"))
			.andExpect(jsonPath("$.latest_review.reviewed_at").value("2026-12-13T09:05:00+09:00"))
			.andExpect(jsonPath("$.telegram.status").value("LINKED"))
			.andExpect(jsonPath("$.telegram.linked_at").value("2026-12-10T21:00:00+09:00"))
			.andExpect(jsonPath("$.telegram").value(hasEntry("expires_at", null)));
	}

	@Test
	@DisplayName("이벤트와 검토 결과가 없으면 빈 배열과 null (키는 그대로 있다)")
	void emptyValues() throws Exception {
		given(this.myHomeService.get(any()))
			.willReturn(new MyHomeResponse(UNIT, 0, List.of(), null, TelegramLinkStatus.notLinked(), List.of()));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.unconfirmed_count").value(0))
			.andExpect(jsonPath("$.unanswered_events").value(hasSize(0)))
			.andExpect(jsonPath("$.recent_events").isArray())
			.andExpect(jsonPath("$.recent_events").isEmpty())
			.andExpect(jsonPath("$").value(hasEntry("latest_review", null)))
			.andExpect(jsonPath("$.telegram.status").value("NOT_LINKED"))
			.andExpect(jsonPath("$.telegram").value(hasEntry("linked_at", null)));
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
		then(this.myHomeService).should(never()).get(any());
	}

}
