package com.villaguard.event;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EventViewRepository extends JpaRepository<EventView, EventViewId> {

	/** 사용자가 연 적이 있는 이벤트 id (A07 '미열람 / 열람 완료'는 운영자 본인 기준) */
	@Query("select v.id.eventId from EventView v where v.id.userId = :userId and v.id.eventId in :eventIds")
	List<String> findViewedEventIds(@Param("userId") Long userId, @Param("eventIds") Collection<String> eventIds);

	/**
	 * 열람 기록 (U04·A07·A08 상세 진입, D-08, BE-10). 처음이면 처음·마지막 열람 시각을 모두 now로 넣고,
	 * 이미 있으면 마지막 열람 시각만 갱신한다.
	 * <p>
	 * 같은 사용자가 두 탭에서 동시에 처음 열어도 PK 중복 예외가 나지 않게 한 문장(INSERT ... ON DUPLICATE KEY UPDATE)으로 처리한다.
	 * 뒤에 온 요청은 PK 행 잠금을 기다렸다가 UPDATE로 바뀐다. 이벤트 행은 FK 확인용 공유 잠금만 잡으므로
	 * 응답·신고(이벤트 행 FOR UPDATE)와는 기다리기만 하고 서로 맞물리지 않는다.
	 * 마지막 열람 시각은 GREATEST로 뒤로 가지 않게 해서 ck_event_view_order(last >= first)를 지킨다.
	 * 저장한 값은 {@link #findByIdForUpdate}로 읽는다.
	 *
	 * @param now 열람 시각 (한국 시간, 초 단위)
	 */
	@Modifying
	@Query(value = """
			INSERT INTO event_view (event_id, user_id, first_viewed_at, last_viewed_at)
			VALUES (:eventId, :userId, :now, :now)
			ON DUPLICATE KEY UPDATE last_viewed_at = GREATEST(last_viewed_at, :now)
			""", nativeQuery = true)
	int recordView(@Param("eventId") String eventId, @Param("userId") Long userId, @Param("now") LocalDateTime now);

	/**
	 * {@link #recordView} 직후 저장된 값을 읽는다 (SELECT ... FOR UPDATE).
	 * <p>
	 * 일반 조회(findById)를 쓰면 안 된다. 두 탭이 같은 초에 처음 열면 뒤 요청의 ON DUPLICATE KEY UPDATE는 값이 같아
	 * 행을 바꾸지 않는데(영향 0행), REPEATABLE READ의 일반 조회는 트랜잭션 앞부분(이벤트 조회)에서 만든 스냅샷을 써서
	 * 앞 요청이 커밋한 행이 보이지 않는다. 잠금 조회는 최신 커밋 값을 읽는다.
	 * 이 행의 배타 잠금은 recordView에서 이미 잡았으므로 잠금이 늘지 않는다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select v from EventView v where v.id = :id")
	Optional<EventView> findByIdForUpdate(@Param("id") EventViewId id);

}
