package com.villaguard.resident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.dto.EventDetail.CurrentResponse;
import com.villaguard.event.dto.EventDetail.ReportDetail;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * POST /api/events/{event_id}/response·/report 입력 검증·응답 형식·오류 코드. 저장·잠금은 EventResponseServiceDbTest.
 */
class EventResponseControllerTest extends WebSecurityTestSupport {

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final OffsetDateTime T = OffsetDateTime.parse("2026-11-02T22:20:11+09:00");

	private ResultActions postJson(String path, String body) throws Exception {
		return this.mockMvc.perform(post("/api/events/" + EVENT_ID + path)
			.header(HttpHeaders.AUTHORIZATION, bearer(this.resident))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	@Nested
	@DisplayName("POST /response")
	class Response {

		@Test
		@DisplayName("201 ResponseResult")
		void created() throws Exception {
			given(eventResponseService.respond(eq(EVENT_ID), any(), any())).willReturn(new ResponseResult(EVENT_ID,
					true, new CurrentResponse(ResponseType.SUSPICIOUS, RESIDENT_ID, T), false));

			postJson("/response", "{\"response\": \"SUSPICIOUS\"}").andExpect(status().isCreated())
				.andExpect(jsonPath("$.event_id").value(EVENT_ID))
				.andExpect(jsonPath("$.confirmed").value(true))
				.andExpect(jsonPath("$.current_response.response").value("SUSPICIOUS"))
				.andExpect(jsonPath("$.current_response.user_id").value(RESIDENT_ID))
				.andExpect(jsonPath("$.current_response.created_at").value("2026-11-02T22:20:11+09:00"))
				.andExpect(jsonPath("$.response_locked").value(false));

			ArgumentCaptor<ResponseRequest> request = ArgumentCaptor.forClass(ResponseRequest.class);
			then(eventResponseService).should().respond(eq(EVENT_ID), any(), request.capture());
			assertThat(request.getValue().response()).isEqualTo(ResponseType.SUSPICIOUS);
		}

		@Test
		@DisplayName("응답이 없으면 400 (errors[].field = response)")
		void missing() throws Exception {
			postJson("/response", "{}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.errors[0].field").value("response"));
			then(eventResponseService).should(never()).respond(any(), any(), any());
		}

		@Test
		@DisplayName("모르는 값이면 400")
		void unknownValue() throws Exception {
			postJson("/response", "{\"response\": \"MAYBE\"}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		}

		@Test
		@DisplayName("신고 후 응답: 409 RESPONSE_LOCKED")
		void locked() throws Exception {
			given(eventResponseService.respond(eq(EVENT_ID), any(), any()))
				.willThrow(new ApiException(ErrorCode.RESPONSE_LOCKED));

			postJson("/response", "{\"response\": \"UNSURE\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RESPONSE_LOCKED"))
				.andExpect(jsonPath("$.message").value("오탐 신고가 접수된 이벤트라 응답을 바꿀 수 없어요."));
		}

	}

	@Nested
	@DisplayName("POST /report")
	class Report {

		@Test
		@DisplayName("201 ReportResult (U06에 그대로). 주민 응답이라 reporter_user_id는 null")
		void created() throws Exception {
			given(eventResponseService.report(eq(EVENT_ID), any(), any())).willReturn(new ReportResult(EVENT_ID,
					true, new CurrentResponse(ResponseType.NORMAL, RESIDENT_ID, T), true, ReportStatus.PENDING,
					new ReportDetail(12L, ReportReason.VISITOR_DELIVERY, "택배 기사님이었어요", true,
							ReportStatus.PENDING, null, T)));

			postJson("/report",
					"{\"reason\": \"VISITOR_DELIVERY\", \"detail\": \"택배 기사님이었어요\", \"training_consent\": true}")
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.confirmed").value(true))
				.andExpect(jsonPath("$.current_response.response").value("NORMAL"))
				.andExpect(jsonPath("$.response_locked").value(true))
				.andExpect(jsonPath("$.report_status").value("PENDING"))
				.andExpect(jsonPath("$.report.report_id").value(12))
				.andExpect(jsonPath("$.report.reason").value("VISITOR_DELIVERY"))
				.andExpect(jsonPath("$.report.detail").value("택배 기사님이었어요"))
				.andExpect(jsonPath("$.report.training_consent").value(true))
				.andExpect(jsonPath("$.report.reporter_user_id").value(nullValue()))
				.andExpect(jsonPath("$.report.created_at").value("2026-11-02T22:20:11+09:00"));

			ArgumentCaptor<ReportRequest> request = ArgumentCaptor.forClass(ReportRequest.class);
			then(eventResponseService).should().report(eq(EVENT_ID), any(), request.capture());
			assertThat(request.getValue().reason()).isEqualTo(ReportReason.VISITOR_DELIVERY);
			assertThat(request.getValue().trainingConsent()).isTrue();
		}

		@Test
		@DisplayName("추가 설명은 없어도 된다")
		void detailOptional() throws Exception {
			postJson("/report", "{\"reason\": \"OTHER\", \"training_consent\": false}")
				.andExpect(status().isCreated());
		}

		@Test
		@DisplayName("사유가 없으면 400 (errors[].field = reason)")
		void reasonMissing() throws Exception {
			postJson("/report", "{\"training_consent\": false}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].field").value("reason"));
			then(eventResponseService).should(never()).report(any(), any(), any());
		}

		@Test
		@DisplayName("학습 활용 동의 칸이 없으면 400 (errors[].field = training_consent)")
		void consentMissing() throws Exception {
			postJson("/report", "{\"reason\": \"OTHER\"}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].field").value("training_consent"));
		}

		@Test
		@DisplayName("모르는 사유면 400")
		void unknownReason() throws Exception {
			postJson("/report", "{\"reason\": \"CAT\", \"training_consent\": false}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		}

		@Test
		@DisplayName("추가 설명 1000자는 받고 1001자는 400 (errors[].field = detail)")
		void detailLength() throws Exception {
			String max = "가".repeat(ReportRequest.DETAIL_MAX);
			postJson("/report", "{\"reason\": \"OTHER\", \"detail\": \"" + max + "\", \"training_consent\": false}")
				.andExpect(status().isCreated());
			postJson("/report",
					"{\"reason\": \"OTHER\", \"detail\": \"" + max + "가\", \"training_consent\": false}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].field").value("detail"));
		}

		@Test
		@DisplayName("이미 신고한 이벤트: 409 REPORT_ALREADY_EXISTS (openapi Conflict 예시 문구)")
		void duplicate() throws Exception {
			given(eventResponseService.report(eq(EVENT_ID), any(), any()))
				.willThrow(new ApiException(ErrorCode.REPORT_ALREADY_EXISTS));

			postJson("/report", "{\"reason\": \"OTHER\", \"training_consent\": false}")
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REPORT_ALREADY_EXISTS"))
				.andExpect(jsonPath("$.message").value("이미 오탐 신고한 이벤트예요."));
		}

	}

}
