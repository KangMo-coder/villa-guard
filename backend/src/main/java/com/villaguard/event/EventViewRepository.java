package com.villaguard.event;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EventViewRepository extends JpaRepository<EventView, EventViewId> {

	/** 사용자가 연 적이 있는 이벤트 id (A07 '미열람 / 열람 완료'는 운영자 본인 기준) */
	@Query("select v.id.eventId from EventView v where v.id.userId = :userId and v.id.eventId in :eventIds")
	List<String> findViewedEventIds(@Param("userId") Long userId, @Param("eventIds") Collection<String> eventIds);

}
