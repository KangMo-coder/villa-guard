package com.villaguard.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.dto.EventDetail;
import com.villaguard.event.dto.EventDetail.CurrentResponse;
import com.villaguard.event.dto.EventDetail.MyView;
import com.villaguard.event.dto.EventDetail.ReportDetail;
import com.villaguard.security.AuthUser;
import com.villaguard.support.WebSecurityTestSupport;
import com.villaguard.user.UnitRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.http.HttpHeaders;

/**
 * GET /api/events/{event_id} 응답 형식·권한 전달. 역할별 값·열람 기록은 EventDetailServiceDbTest.
 */
class EventDetailControllerTest extends WebSecurityTestSupport {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final String URL = "/api/events/" + EVENT_ID;

	private static final OffsetDateTime T = OffsetDateTime.parse("2026-11-02T22:14:05+09:00");

	/** openapi 예시 operator_reported와 같은 모양 (주민 응답이라 운영자 전용 값은 null) */
	private static EventDetail residentDetail() {
		return new EventDetail(EVENT_ID, "cam-01", "zone-201-door", "201호 현관", ZoneType.PRIVATE,
				List.of(new UnitRef(2L, "201호")), EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT,
				EventStatus.ENDED, T, T.plusSeconds(43), T.plusSeconds(1), null, null, ClipStatus.READY,
				"http://localhost:8080/api/clips/" + EVENT_ID + "?expires=1&signature=x", T.plusMinutes(10),
				new MyView(T.plusMinutes(1), T.plusMinutes(2)), true,
				new CurrentResponse(ResponseType.NORMAL, 3L, T.plusMinutes(6)), true, ReportStatus.PENDING,
				new ReportDetail(12L, ReportReason.VISITOR_DELIVERY, "택배 기사님이었어요", true, ReportStatus.PENDING,
						null, T.plusMinutes(6)),
				null, null, null);
	}

	@Test
	@DisplayName("200: 필드 이름은 snake_case, 값이 없는 칸도 null로 내보낸다 (openapi EventDetail required)")
	void shape() throws Exception {
		given(this.eventDetailService.get(eq(EVENT_ID), any())).willReturn(residentDetail());

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.zone_type").value("PRIVATE"))
			.andExpect(jsonPath("$.units[0].unit_id").value(2))
			.andExpect(jsonPath("$.units[0].name").value("201호"))
			.andExpect(jsonPath("$.started_at").value("2026-11-02T22:14:05+09:00"))
			.andExpect(jsonPath("$.received_at").value("2026-11-02T22:14:06+09:00"))
			.andExpect(jsonPath("$.confidence").value(nullValue()))
			.andExpect(jsonPath("$.model_version").value(nullValue()))
			.andExpect(jsonPath("$.clip_status").value("READY"))
			.andExpect(jsonPath("$.clip_url_expires_at").value("2026-11-02T22:24:05+09:00"))
			.andExpect(jsonPath("$.my_view.first_viewed_at").value("2026-11-02T22:15:05+09:00"))
			.andExpect(jsonPath("$.my_view.last_viewed_at").value("2026-11-02T22:16:05+09:00"))
			.andExpect(jsonPath("$.confirmed").value(true))
			.andExpect(jsonPath("$.current_response.response").value("NORMAL"))
			.andExpect(jsonPath("$.current_response.user_id").value(3))
			.andExpect(jsonPath("$.response_locked").value(true))
			.andExpect(jsonPath("$.report_status").value("PENDING"))
			.andExpect(jsonPath("$.report.report_id").value(12))
			.andExpect(jsonPath("$.report.training_consent").value(true))
			.andExpect(jsonPath("$.report.reporter_user_id").value(nullValue()))
			.andExpect(jsonPath("$.verdict").value(nullValue()))
			.andExpect(jsonPath("$.operator_checked_at").value(nullValue()))
			.andExpect(jsonPath("$.repeat_analysis").value(nullValue()))
			// required 칸이 null이어도 키는 있어야 한다 (jsonPath exists()는 null을 없는 것으로 봐서 hasKey로 확인)
			.andExpect(jsonPath("$", hasKey("repeat_analysis")))
			.andExpect(jsonPath("$", hasKey("verdict")));
	}

	@Test
	@DisplayName("운영자 confidence는 숫자로 내보낸다")
	void operatorConfidence() throws Exception {
		EventDetail d = residentDetail();
		EventDetail operatorDetail = new EventDetail(d.eventId(), d.cameraId(), d.zoneId(), d.zoneName(),
				d.zoneType(), d.units(), d.level(), d.action(), d.status(), d.startedAt(), d.endedAt(), d.receivedAt(),
				new BigDecimal("0.95"), "door-gru-0.1", d.clipStatus(), d.clipUrl(), d.clipUrlExpiresAt(), d.myView(),
				d.confirmed(), d.currentResponse(), d.responseLocked(), d.reportStatus(), d.report(), d.verdict(),
				null, null);
		given(this.eventDetailService.get(eq(EVENT_ID), any())).willReturn(operatorDetail);

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.confidence").value(0.95))
			.andExpect(jsonPath("$.model_version").value("door-gru-0.1"));
	}

	@Test
	@DisplayName("로그인한 사용자(역할·세대)를 서비스에 넘긴다")
	void passesViewer() throws Exception {
		given(this.eventDetailService.get(eq(EVENT_ID), any())).willReturn(residentDetail());

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isOk());

		ArgumentCaptor<AuthUser> viewer = ArgumentCaptor.forClass(AuthUser.class);
		then(this.eventDetailService).should().get(eq(EVENT_ID), viewer.capture());
		assertThat(viewer.getValue().userId()).isEqualTo(RESIDENT_ID);
		assertThat(viewer.getValue().unitId()).isEqualTo(UNIT_ID);
	}

	@Test
	@DisplayName("다른 세대·공용 영역 이벤트: 403 FORBIDDEN")
	void forbidden() throws Exception {
		given(this.eventDetailService.get(eq(EVENT_ID), any())).willThrow(new ApiException(ErrorCode.FORBIDDEN));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"))
			.andExpect(jsonPath("$.message").value(MSG_FORBIDDEN));
	}

	@Test
	@DisplayName("없는 이벤트: 404 NOT_FOUND")
	void notFound() throws Exception {
		given(this.eventDetailService.get(eq(EVENT_ID), any())).willThrow(new ApiException(ErrorCode.NOT_FOUND));

		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	@DisplayName("워커 키로는 상세를 볼 수 없다: JWT가 없으면 401 (같은 경로의 PATCH만 워커용)")
	void workerKeyIsNotEnough() throws Exception {
		this.mockMvc.perform(get(URL).header("X-Worker-Key", "test-only-worker-key-0123456789abcdefghij"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

}
