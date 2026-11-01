package com.villaguard.camera;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 카메라 저장소. BE-4(이벤트 수신)에서는 camera_id 존재 확인만 쓴다.
 * 카메라 설정·수신 상태 조회는 BE-8·BE-9에서 필요한 메서드를 추가한다.
 */
public interface CameraRepository extends JpaRepository<Camera, String> {

}
