package com.villaguard.event;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface OperatorVerdictRepository extends JpaRepository<OperatorVerdict, Long> {

	boolean existsByEvent_Id(String eventId);

	/** 목록 응답의 판정 값을 한 번에 */
	List<OperatorVerdict> findByEvent_IdIn(Collection<String> eventIds);

}
