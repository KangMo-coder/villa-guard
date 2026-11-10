package com.villaguard.event;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FpReportRepository extends JpaRepository<FpReport, Long> {

	/**
	 * A08 신고 목록. 이벤트·영역·응답(신고자)을 함께 불러온다.
	 * idx_fp_report_status_created(status, created_at) 인덱스를 탄다.
	 */
	@EntityGraph(attributePaths = { "event", "event.zone", "response" })
	Page<FpReport> findByStatus(ReportStatus status, Pageable pageable);

	Optional<FpReport> findByEvent_Id(String eventId);

	/** 신고가 있는지 (U04 응답 잠금·U05 중복 신고 확인, BE-10) */
	boolean existsByEvent_Id(String eventId);

	/** 목록 응답의 신고 상태를 한 번에 */
	List<FpReport> findByEvent_IdIn(Collection<String> eventIds);

}
