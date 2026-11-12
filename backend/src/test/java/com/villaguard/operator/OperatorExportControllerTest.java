package com.villaguard.operator;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import com.villaguard.common.error.ApiException;
import com.villaguard.operator.ExportService.ExportData;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * GET /api/operator/export 입력 검증·권한·응답 헤더 (openapi exportVerdicts).
 * 대상 조회는 ExportServiceDbTest, ZIP 내용은 ExportZipWriterTest에서 확인한다.
 */
class OperatorExportControllerTest extends WebSecurityTestSupport {

	private static final String URL = "/api/operator/export";

	private static final String FROM = "2026-11-01T00:00:00+09:00";

	private static final String TO = "2026-12-01T00:00:00+09:00";

	private static final ExportData EMPTY = new ExportData(List.of(), Map.of());

	/** 쿼리 값은 param으로 넣는다 (URL 문자열에 +를 넣으면 공백으로 읽힘) */
	private static MockHttpServletRequestBuilder export(String from, String to, String format) {
		MockHttpServletRequestBuilder request = get(URL);
		if (from != null) {
			request.param("from", from);
		}
		if (to != null) {
			request.param("to", to);
		}
		if (format != null) {
			request.param("format", format);
		}
		return request;
	}

	@Test
	@DisplayName("성공: 200 application/zip, 파일 이름은 한국 날짜 기준 export_20261101_20261201.zip, 기본 형식 json")
	void ok() throws Exception {
		given(this.exportService.collect(any(), any())).willReturn(EMPTY);

		MvcResult started = this.mockMvc
			.perform(export(FROM, TO, null).header(HttpHeaders.AUTHORIZATION,
					bearer(this.operator)))
			.andExpect(request().asyncStarted())
			.andReturn();
		this.mockMvc.perform(asyncDispatch(started))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/zip"))
			.andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
					"attachment; filename=\"export_20261101_20261201.zip\""));

		then(this.exportService).should()
			.collect(OffsetDateTime.parse("2026-11-01T00:00:00+09:00"),
					OffsetDateTime.parse("2026-12-01T00:00:00+09:00"));
		then(this.exportZipWriter).should().write(eq(EMPTY), eq(ExportFormat.JSON), any());
	}

	@Test
	@DisplayName("format=csv면 CSV로 쓴다 (대소문자 무관)")
	void csv() throws Exception {
		given(this.exportService.collect(any(), any())).willReturn(EMPTY);

		MvcResult started = this.mockMvc
			.perform(export(FROM, TO, "CSV").header(HttpHeaders.AUTHORIZATION,
					bearer(this.operator)))
			.andReturn();
		this.mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk());

		then(this.exportZipWriter).should().write(eq(EMPTY), eq(ExportFormat.CSV), any());
	}

	@Test
	@DisplayName("UTC로 받아도 파일 이름은 한국 날짜 (2026-10-31T15:00Z = 11/1 00:00 KST)")
	void fileNameInKst() {
		org.assertj.core.api.Assertions
			.assertThat(OperatorExportController.fileName(OffsetDateTime.parse("2026-10-31T15:00:00Z"),
					OffsetDateTime.parse("2026-11-30T15:00:00Z")))
			.isEqualTo("export_20261101_20261201.zip");
	}

	@Test
	@DisplayName("형식이 json·csv가 아니면 400 (errors[].field = format), 조회하지 않음")
	void badFormat() throws Exception {
		this.mockMvc
			.perform(export(FROM, TO, "xlsx").header(HttpHeaders.AUTHORIZATION,
					bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("format"));
		then(this.exportService).should(never()).collect(any(), any());
	}

	@Test
	@DisplayName("from이 to보다 늦으면 서비스의 400(errors[].field = to)이 그대로 나간다")
	void fromAfterTo() throws Exception {
		given(this.exportService.collect(any(), any())).willThrow(ApiException.invalid("to", "from보다 뒤여야 해요."));

		this.mockMvc
			.perform(export(TO, FROM, null).header(HttpHeaders.AUTHORIZATION,
					bearer(this.operator)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("to"));
	}

	@Test
	@DisplayName("from·to가 없거나 날짜 형식이 아니면 400")
	void missingOrBadTime() throws Exception {
		String[][] cases = { { null, TO }, { FROM, null }, { "2026-11-01", TO }, { "yesterday", TO } };
		for (String[] c : cases) {
			this.mockMvc.perform(export(c[0], c[1], null).header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		}
		then(this.exportService).should(never()).collect(any(), any());
	}

	@Test
	@DisplayName("주민은 403, 토큰 없으면 401")
	void auth() throws Exception {
		this.mockMvc
			.perform(export(FROM, TO, null).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mockMvc.perform(export(FROM, TO, null)).andExpect(status().isUnauthorized());
		then(this.exportService).should(never()).collect(any(), any());
	}

}
