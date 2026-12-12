package com.villaguard.resident;

import java.util.List;

import com.villaguard.event.Event;
import com.villaguard.event.OperatorVerdict;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * U02 홈 현황용 조회 (읽기만). 보이는 이벤트의 범위는 U03 목록(EventRepository.UNIT_FILTER)과 같다:
 * 그 세대에 매핑된 세대 전용 영역만 보고, 공용 영역은 매핑이 잘못 들어가 있어도 뺀다 (D-04).
 */
public interface MyHomeRepository extends Repository<Event, String> {

	/**
	 * 미확인 이벤트 수: 이 세대 사용자의 응답이 없고(D-08) 오탐 신고도 없는 이벤트.
	 * 신고는 이벤트 단위라(D-07) 다른 세대가 먼저 신고해 이 세대가 응답할 수 없게 된 이벤트도 빠진다.
	 */
	@Query("""
			select count(e) from Event e
			join e.zone z
			join ZoneUnit zu on zu.id.zoneId = z.id and zu.id.unitId = :unitId
			where z.type = com.villaguard.camera.ZoneType.PRIVATE
			  and not exists (select 1 from FpReport f where f.event.id = e.id)
			  and not exists (
			        select 1 from UserResponse r where r.event.id = e.id and r.user.unitId = :unitId)
			""")
	long countUnconfirmed(@Param("unitId") Long unitId);

	/**
	 * 오탐 신고가 있는 이벤트의 판정을 판정 시각이 늦은 순으로. 같은 초면 나중에 저장한 것이 먼저다.
	 * 신고 없이 운영자가 판정한 이벤트는 주민에게 보이지 않는다 (D-06, UnitEventStatus.visibleVerdict와 같은 기준).
	 * 이벤트와 영역을 함께 불러온다.
	 */
	@Query("""
			select v from OperatorVerdict v
			join fetch v.event e
			join fetch e.zone z
			join ZoneUnit zu on zu.id.zoneId = z.id and zu.id.unitId = :unitId
			where z.type = com.villaguard.camera.ZoneType.PRIVATE
			  and exists (select 1 from FpReport f where f.event.id = e.id)
			order by v.createdAt desc, v.id desc
			""")
	List<OperatorVerdict> findLatestReviews(@Param("unitId") Long unitId, Limit limit);

}
