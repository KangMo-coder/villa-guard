package com.villaguard.camera;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 감시영역 저장소. 영역 생성·수정(BE-8)에 필요한 메서드는 그 작업에서 추가한다.
 */
public interface ZoneRepository extends JpaRepository<Zone, String> {

	/**
	 * 영역 행을 잠그고 읽는다 (SELECT ... FOR UPDATE, BE-4).
	 * 같은 영역의 이벤트 생성·상향을 한 줄로 세워서, 동시에 들어온 이벤트끼리 5분 재발송 제한(D-10)을
	 * 서로 못 보고 알림 작업을 두 번 만드는 일을 막는다. 잠금은 트랜잭션이 끝날 때 풀린다.
	 * 카메라 행까지 잠그지 않도록 fetch join을 쓰지 않는다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select z from Zone z where z.id = :id")
	Optional<Zone> findByIdForUpdate(@Param("id") String id);

	/** 카메라의 감시영역. 응답 순서가 매번 같도록 id 순 (BE-8 워커 config) */
	@Query("select z from Zone z where z.camera.id = :cameraId order by z.id")
	List<Zone> findByCameraId(@Param("cameraId") String cameraId);

	/** A06 목록 (카메라를 골랐을 때). 정렬은 Pageable로 */
	Page<Zone> findByCamera_Id(String cameraId, Pageable pageable);

}
