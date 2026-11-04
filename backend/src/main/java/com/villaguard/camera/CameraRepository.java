package com.villaguard.camera;

import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 카메라 저장소. BE-4(이벤트 수신)에서는 camera_id 존재 확인만 쓴다.
 * 카메라 설정·수신 상태 조회는 BE-8·BE-9에서 필요한 메서드를 추가한다.
 */
public interface CameraRepository extends JpaRepository<Camera, String> {

	/**
	 * 카메라 행을 SELECT ... FOR UPDATE로 잠근다. A06 영역 생성에서만 쓴다.
	 * 같은 카메라에 영역 두 개를 동시에 만들 때, 둘 다 FK 확인용 공유 잠금을 잡은 뒤 config_updated_at을 바꾸려다
	 * 서로 기다리는 교착을 막으려고 처음부터 배타 잠금을 잡는다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Camera c where c.id = :id")
	Optional<Camera> findByIdForUpdate(@Param("id") String id);

}
