package com.villaguard.camera.heartbeat;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 워커 수신 상태 보고 API (contracts 3.5). 인증은 SecurityConfig 워커 체인(X-Worker-Key)에서 한다.
 * 워커가 카메라마다 60초마다 보낸다. 정상 보고는 로그를 남기지 않는다.
 */
@RestController
public class CameraHeartbeatController {

	private final CameraHeartbeatService heartbeatService;

	public CameraHeartbeatController(CameraHeartbeatService heartbeatService) {
		this.heartbeatService = heartbeatService;
	}

	/** 204 본문 없음. 없는 카메라 404, 형식 오류 400 */
	@PostMapping("/api/cameras/{cameraId}/heartbeat")
	public ResponseEntity<Void> report(@PathVariable String cameraId, @Valid @RequestBody HeartbeatRequest request) {
		this.heartbeatService.receive(cameraId, request);
		return ResponseEntity.noContent().build();
	}

}
