package com.villaguard.operator;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.villaguard.camera.ZoneUnitRepository;
import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.FpReport;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.OperatorVerdictRepository;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.VerdictType;
import com.villaguard.user.UnitRef;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A08 신고 목록 (openapi listReports, D-06).
 * 기본은 검토 대기(PENDING)이고, 먼저 들어온 신고부터 검토하도록 접수 시각이 오래된 순으로 준다.
 */
@Service
public class OperatorReportService {

	/** 접수 시각이 같으면 id 순 (페이지가 바뀌어도 순서가 흔들리지 않게) */
	private static final Sort OLDEST_FIRST = Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id"));

	private final FpReportRepository fpReportRepository;

	private final ZoneUnitRepository zoneUnitRepository;

	private final OperatorVerdictRepository verdictRepository;

	public OperatorReportService(FpReportRepository fpReportRepository, ZoneUnitRepository zoneUnitRepository,
			OperatorVerdictRepository verdictRepository) {
		this.fpReportRepository = fpReportRepository;
		this.zoneUnitRepository = zoneUnitRepository;
		this.verdictRepository = verdictRepository;
	}

	/**
	 * @param status 검토 상태. null이면 PENDING
	 */
	@Transactional(readOnly = true)
	public PageResponse<ReportListItem> list(ReportStatus status, int page, int size) {
		ReportStatus target = (status != null) ? status : ReportStatus.PENDING;
		Page<FpReport> reports = this.fpReportRepository.findByStatus(target, PageQuery.of(page, size, OLDEST_FIRST));

		// 대상 세대와 판정은 페이지 단위로 한 번씩만 조회 (N+1 방지)
		List<String> zoneIds = reports.stream().map((r) -> r.getEvent().getZone().getId()).distinct().toList();
		List<String> eventIds = reports.stream().map((r) -> r.getEvent().getId()).toList();
		Map<String, List<UnitRef>> unitsByZone = this.zoneUnitRepository.findUnitRefsByZoneIds(zoneIds);
		Map<String, VerdictType> verdictByEvent = eventIds.isEmpty() ? Map.of()
				: this.verdictRepository.findByEvent_IdIn(eventIds)
					.stream()
					.collect(Collectors.toMap((v) -> v.getEvent().getId(), OperatorVerdict::getVerdict));

		List<ReportListItem> items = reports.stream()
			.map((r) -> ReportListItem.of(r, unitsByZone.getOrDefault(r.getEvent().getZone().getId(), List.of()),
					verdictByEvent.get(r.getEvent().getId())))
			.toList();
		return PageResponse.of(reports, items);
	}

}
