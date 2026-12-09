package com.villaguard.event;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

	/**
	 * 클립 30일 삭제 대상 이벤트 중 아직 판정되지 않은(status) 신고 건수 (BE-19 확인 모드 로그용, #109 원모님 리뷰).
	 * 지워지면 운영자도 클립을 볼 수 없으니 확인 모드로 지켜보는 동안 먼저 판정할 수 있게 알려 준다.
	 * 이벤트 조건은 EventRepository.findClipRetentionTargetIds와 같다
	 */
	@Query("""
			select count(r) from FpReport r join r.event e
			where r.status = :status and e.clipDeletedAt is null and e.clipUploadedAt <= :cutoff
			""")
	long countOnClipRetentionTargets(@Param("status") ReportStatus status, @Param("cutoff") LocalDateTime cutoff);

}
