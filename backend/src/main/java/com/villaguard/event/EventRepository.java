package com.villaguard.event;

import java.util.Optional;

import jakarta.persistence.LockModeType;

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

}
