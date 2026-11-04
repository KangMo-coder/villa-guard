package com.villaguard.operator;

import static org.hamcrest.Matchers.hasSize;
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
import com.villaguard.event.ReportStatus;
import com.villaguard.event.VerdictType;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * POST /api/operator/events/{event_id}/verdict 입력 검증·권한·응답 형식 (openapi createVerdict).
 * 저장·잠금·신고 상태 변경은 VerdictServiceDbTest에서 확인한다.
 */
class VerdictControllerTest extends WebSecurityTestSupport {

	private static final String EVENT_ID = "e0000000-0000-4000-8000-000000000004";

	private static final String URL = "/api/operator/events/" + EVENT_ID + "/verdict";

	private ResultActions postAs(String bearer, String body) throws Exception {
		return this.mockMvc.perform(post(URL).header(HttpHeaders.AUTHORIZATION, bearer)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	@Test
	@DisplayName("저장 성공: 201, 판정·근거·운영자·시각과 신고 상태")
	void created() throws Exception {
		VerdictResult result = new VerdictResult(EVENT_ID,
				new VerdictResult.VerdictDetail(VerdictType.FALSE_POSITIVE, "택배를 두고 떠남", OPERATOR_ID,
						OffsetDateTime.parse("2026-11-03T09:05:00+09:00")),
				ReportStatus.REVIEWED);
		given(this.verdictService.create(eq(EVENT_ID), any(), any())).willReturn(result);

		postAs(bearer(this.operator), "{\"verdict\": \"FALSE_POSITIVE\", \"note\": \"택배를 두고 떠남\"}")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.event_id").value(EVENT_ID))
			.andExpect(jsonPath("$.verdict.verdict").value("FALSE_POSITIVE"))
			.andExpect(jsonPath("$.verdict.note").value("택배를 두고 떠남"))
			.andExpect(jsonPath("$.verdict.operator_id").value(OPERATOR_ID))
			.andExpect(jsonPath("$.verdict.created_at").value("2026-11-03T09:05:00+09:00"))
			.andExpect(jsonPath("$.report_status").value("REVIEWED"));
	}

	@Test
	@DisplayName("근거 없는 판정: 400 INVALID_REQUEST, errors[].field = note")
	void noteMissing() throws Exception {
		postAs(bearer(this.operator), "{\"verdict\": \"FALSE_POSITIVE\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors", hasSize(1)))
			.andExpect(jsonPath("$.errors[0].field").value("note"));
		then(this.verdictService).should(never()).create(any(), any(), any());
	}

	@Test
	@DisplayName("근거가 빈 문자열이나 공백만이면 400 (errors[].field = note)")
	void noteBlank() throws Exception {
		for (String note : new String[] { "", "   ", "\\n\\t" }) {
			postAs(bearer(this.operator), "{\"verdict\": \"TRUE_POSITIVE\", \"note\": \"" + note + "\"}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.errors[0].field").value("note"));
		}
		then(this.verdictService).should(never()).create(any(), any(), any());
	}

	@Test
	@DisplayName("판정 값이 없으면 400 (errors[].field = verdict)")
	void verdictMissing() throws Exception {
		postAs(bearer(this.operator), "{\"note\": \"근거\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("verdict"));
	}

	@Test
	@DisplayName("판정 값이 3종이 아니면 400")
	void verdictUnknown() throws Exception {
		postAs(bearer(this.operator), "{\"verdict\": \"MAYBE\", \"note\": \"근거\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		then(this.verdictService).should(never()).create(any(), any(), any());
	}

	@Test
	@DisplayName("이미 판정한 이벤트: 409 VERDICT_ALREADY_EXISTS")
	void alreadyExists() throws Exception {
		given(this.verdictService.create(eq(EVENT_ID), any(), any()))
			.willThrow(new ApiException(ErrorCode.VERDICT_ALREADY_EXISTS));

		postAs(bearer(this.operator), "{\"verdict\": \"INCONCLUSIVE\", \"note\": \"화면이 어두움\"}")
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("VERDICT_ALREADY_EXISTS"))
			.andExpect(jsonPath("$.message").value("이미 판정한 이벤트예요."));
	}

	@Test
	@DisplayName("주민이 판정 API를 호출하면 403")
	void residentForbidden() throws Exception {
		postAs(bearer(this.resident), "{\"verdict\": \"FALSE_POSITIVE\", \"note\": \"근거\"}")
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		then(this.verdictService).should(never()).create(any(), any(), any());
	}

	@Test
	@DisplayName("로그인하지 않으면 401")
	void unauthorized() throws Exception {
		this.mockMvc
			.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
				.content("{\"verdict\": \"FALSE_POSITIVE\", \"note\": \"근거\"}"))
			.andExpect(status().isUnauthorized());
	}

}
