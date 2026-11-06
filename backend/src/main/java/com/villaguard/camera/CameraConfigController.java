package com.villaguard.camera;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/cameras/{camera_id}/config: 워커 카메라 설정 (contracts 3.4).
 * X-Worker-Key로만 호출한다(SecurityConfig 워커 체인). 운영자 JWT로는 401.
 */
@RestController
public class CameraConfigController {

	private final CameraConfigService cameraConfigService;

	public CameraConfigController(CameraConfigService cameraConfigService) {
		this.cameraConfigService = cameraConfigService;
	}

	@GetMapping("/api/cameras/{cameraId}/config")
	public CameraConfigResponse config(@PathVariable String cameraId) {
		return this.cameraConfigService.getConfig(cameraId);
	}

}
