package com.villaguard.operator;

import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.ReportStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/operator/reports: A08 신고 목록. OPERATOR만 (SecurityConfig /api/operator/**, 주민은 403).
 * 클립과 상세는 GET /api/events/{event_id}(BE-10)로 본다.
 */
@RestController
public class OperatorReportController {

	private final OperatorReportService operatorReportService;

	public OperatorReportController(OperatorReportService operatorReportService) {
		this.operatorReportService = operatorReportService;
	}

	@GetMapping("/api/operator/reports")
	public PageResponse<ReportListItem> list(@RequestParam(required = false) ReportStatus status,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PageQuery.DEFAULT_SIZE) int size) {
		PageQuery.validate(page, size);
		return this.operatorReportService.list(status, page, size);
	}

}
