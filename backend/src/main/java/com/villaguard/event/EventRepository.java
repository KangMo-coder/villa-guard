package com.villaguard.event;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.villaguard.camera.ZoneType;
import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 이벤트 저장소. Event는 AssignedIdEntity라서 새 객체를 save하면 항상 INSERT이고,
 * 같은 id가 있으면 덮어쓰지 않고 PK 중복 예외가 난다 (contracts 1.4).
 */
public interface EventRepository extends JpaRepository<Event, String> {

	/**
	 * 이벤트 행을 잠그고 읽는다 (SELECT ... FOR UPDATE, BE-4 PATCH).
	 * 같은 이벤트의 PATCH가 동시에 와도 한 줄로 처리해서, 예를 들어 서로 다른 ended_at이 둘 다 저장되지 않게 한다.
	 * 트랜잭션의 첫 조회로 불러야 다른 요청이 커밋한 최신 값을 읽는다(잠금 없이 먼저 읽으면 그 값이 남음).
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select e from Event e where e.id = :id")
	Optional<Event> findByIdForUpdate(@Param("id") String id);

	/** A07 필터 조건 (search와 count가 같이 씀). 비어 있는 조건(null)은 걸지 않는다 */
	String OPERATOR_FILTER = """
			where (:from is null or e.startedAt >= :from)
			  and (:to is null or e.startedAt < :to)
			  and (:zoneType is null or z.type = :zoneType)
			  and e.level in :levels
			  and e.action in :actions
			  and (:unitId is null or exists (
			        select 1 from ZoneUnit zu where zu.id.zoneId = z.id and zu.id.unitId = :unitId))
			  and (:viewed is null
			       or (:viewed = true and exists (
			            select 1 from EventView v where v.id.eventId = e.id and v.id.userId = :viewerId))
			       or (:viewed = false and not exists (
			            select 1 from EventView v2 where v2.id.eventId = e.id and v2.id.userId = :viewerId)))
			""";

	/**
	 * A07 운영자 이벤트 목록 (세대 전용·공용 모두). 영역을 함께 불러온다. 정렬은 Pageable로(started_at 최신순).
	 *
	 * @param levels 등급. 필터가 없으면 전체 값을 넘긴다 (빈 IN을 피하려고)
	 * @param actions 행동. 위와 같음
	 * @param viewed 운영자 본인(viewerId)의 열람 여부. null이면 전체
	 */
	@Query(value = "select e from Event e join fetch e.zone z " + OPERATOR_FILTER,
			countQuery = "select count(e) from Event e join e.zone z " + OPERATOR_FILTER)
	Page<Event> searchForOperator(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
			@Param("zoneType") ZoneType zoneType, @Param("unitId") Long unitId,
			@Param("levels") Collection<EventLevel> levels, @Param("actions") Collection<EventAction> actions,
			@Param("viewed") Boolean viewed, @Param("viewerId") Long viewerId, Pageable pageable);

	String UNANSWERED = """
			  not exists (select 1 from FpReport f where f.event.id = e.id)
			  and not exists (
			        select 1 from UserResponse r where r.event.id = e.id and r.user.unitId = :unitId)
			""";

	/**
	 * U03 조건 (search와 count가 같이 씀). 그 세대에 매핑된 세대 전용 영역만 본다.
	 * 공용 영역은 매핑을 만들지 않지만(tables.md 1.2) 잘못 들어가도 보이지 않게 영역 유형도 확인한다 (D-04).
	 * zone_unit PK가 (zone_id, unit_id)라 join해도 이벤트가 겹치지 않는다.
	 */
	String UNIT_FILTER = """
			join ZoneUnit zu on zu.id.zoneId = z.id and zu.id.unitId = :unitId
			where z.type = com.villaguard.camera.ZoneType.PRIVATE
			  and (:from is null or e.startedAt >= :from)
			  and (:to is null or e.startedAt < :to)
			  and e.level in :levels
			  and e.action in :actions
			  and (:viewed is null
			       or (:viewed = true and exists (
			            select 1 from EventView v where v.id.eventId = e.id and v.id.userId = :viewerId))
			       or (:viewed = false and not exists (
			            select 1 from EventView v2 where v2.id.eventId = e.id and v2.id.userId = :viewerId)))
			  and (:unanswered = false or (
			""" + UNANSWERED + "))";

	/**
	 * U03 내 세대 이벤트 목록. 영역을 함께 불러온다. 정렬은 Pageable로(started_at 최신순, 같으면 id).
	 * fetch join이 있어 count 쿼리는 따로 적는다.
	 *
	 * @param levels 등급. 필터가 없으면 전체 값을 넘긴다 (빈 IN을 피하려고)
	 * @param actions 행동. 위와 같음
	 * @param viewed 로그인한 사용자 본인(viewerId)의 열람 여부. null이면 전체
	 */
	@Query(value = "select e from Event e join fetch e.zone z " + UNIT_FILTER,
			countQuery = "select count(e) from Event e join e.zone z " + UNIT_FILTER)
	Page<Event> searchForUnit(@Param("unitId") Long unitId, @Param("from") LocalDateTime from,
			@Param("to") LocalDateTime to, @Param("levels") Collection<EventLevel> levels,
			@Param("actions") Collection<EventAction> actions, @Param("viewed") Boolean viewed,
			@Param("viewerId") Long viewerId, @Param("unanswered") boolean unanswered, Pageable pageable);

	/**
	 * [Should] 클립 30일 삭제 대상 id (D-11, BE-19). 업로드 시각이 cutoff 이전이고 아직 지우지 않은 클립을 오래된 순으로.
	 * clip_key와 clip_uploaded_at은 함께만 있어서(ck_event_clip_pair) 업로드 시각 조건이 곧 "클립 있음"이다.
	 * 인덱스: idx_event_clip_retention (clip_deleted_at, clip_uploaded_at). 개수는 Pageable로 자른다(count 쿼리 없음)
	 */
	@Query("""
			select e.id from Event e
			where e.clipDeletedAt is null and e.clipUploadedAt <= :cutoff
			order by e.clipUploadedAt
			""")
	List<String> findClipRetentionTargetIds(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);

	/** [Should] 클립 30일 삭제 대상 건수 (BE-19 확인 모드 로그용). 조건은 {@link #findClipRetentionTargetIds}와 같다 */
	@Query("select count(e) from Event e where e.clipDeletedAt is null and e.clipUploadedAt <= :cutoff")
	long countClipRetentionTargets(@Param("cutoff") LocalDateTime cutoff);

}
