package com.villaguard.operator;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

import com.villaguard.common.time.KstTime;
import com.villaguard.operator.ExportService.ExportData;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * GET /api/operator/export: 판정 완료 데이터 ZIP (BE-10, D-12). OPERATOR만 (SecurityConfig /api/operator/**).
 * 화면 없이 운영자가 직접 호출한다(자동 재학습 없음).
 */
@RestController
public class OperatorExportController {

	private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

	private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

	private final ExportService exportService;

	private final ExportZipWriter zipWriter;

	public OperatorExportController(ExportService exportService, ExportZipWriter zipWriter) {
		this.exportService = exportService;
		this.zipWriter = zipWriter;
	}

	/**
	 * DB 조회와 입력 검증은 응답을 쓰기 전에 끝낸다(400이 ZIP 중간에 섞이지 않게). ZIP 본문은 스트리밍으로 쓴다
	 * (클립이 많아도 메모리에 다 올리지 않음).
	 */
	@GetMapping("/api/operator/export")
	public ResponseEntity<StreamingResponseBody> export(
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
			@RequestParam(defaultValue = "json") String format) {
		ExportFormat exportFormat = ExportFormat.parse(format);
		ExportData data = this.exportService.collect(from, to);
		StreamingResponseBody body = (out) -> this.zipWriter.write(data, exportFormat, out);
		return ResponseEntity.ok()
			.contentType(ZIP)
			.header(HttpHeaders.CONTENT_DISPOSITION,
					ContentDisposition.attachment().filename(fileName(from, to)).build().toString())
			.body(body);
	}

	/** export_20261101_20261201.zip (한국 날짜 기준) */
	static String fileName(OffsetDateTime from, OffsetDateTime to) {
		return "export_" + FILE_DATE.format(KstTime.fromApi(from)) + "_" + FILE_DATE.format(KstTime.fromApi(to))
				+ ".zip";
	}

}
