package com.villaguard.event;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserResponseRepository extends JpaRepository<UserResponse, Long> {

	/**
	 * 이벤트별 현재 응답 = 같은 이벤트에서 id가 가장 큰 행 (D-06, tables.md user_response).
	 * idx_user_response_event(event_id, id) 인덱스를 탄다.
	 */
	@Query("""
			select r from UserResponse r
			where r.event.id in :eventIds
			  and r.id = (select max(r2.id) from UserResponse r2 where r2.event.id = r.event.id)
			""")
	List<UserResponse> findCurrentByEventIdIn(@Param("eventIds") Collection<String> eventIds);

	/**
	 * 세대별 현재 응답 = 그 세대 사용자들의 응답 중 이벤트별로 id가 가장 큰 행 (D-06 세대 단위, D-09).
	 * 영역 하나에 세대가 여러 개일 수 있어(#70) 다른 세대의 응답은 보지 않는다. U03 목록·U04 상세가 같이 쓴다.
	 */
	@Query("""
			select r from UserResponse r
			where r.event.id in :eventIds
			  and r.user.unitId = :unitId
			  and r.id = (select max(r2.id) from UserResponse r2
			              where r2.event.id = r.event.id and r2.user.unitId = :unitId)
			""")
	List<UserResponse> findUnitCurrentByEventIdIn(@Param("unitId") Long unitId,
			@Param("eventIds") Collection<String> eventIds);

}
