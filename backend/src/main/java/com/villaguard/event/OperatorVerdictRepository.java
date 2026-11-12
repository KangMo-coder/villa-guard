package com.villaguard.event;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OperatorVerdictRepository extends JpaRepository<OperatorVerdict, Long> {

	boolean existsByEvent_Id(String eventId);

	/** 목록 응답의 판정 값을 한 번에 */
	List<OperatorVerdict> findByEvent_IdIn(Collection<String> eventIds);

	/**
	 * 내보내기(BE-10, D-12) 대상: 판정 시각이 from 이상 to 미만. 판정 시각 순.
	 * 이벤트·영역·카메라를 함께 불러온다 (ExportRecord에 영역·해상도가 들어감).
	 */
	@Query("""
			select v from OperatorVerdict v
			join fetch v.event e
			join fetch e.zone
			join fetch e.camera
			where v.createdAt >= :from and v.createdAt < :to
			order by v.createdAt, v.id
			""")
	List<OperatorVerdict> findForExport(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

}
