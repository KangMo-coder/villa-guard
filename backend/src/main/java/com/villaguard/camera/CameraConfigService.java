package com.villaguard.camera;

import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 워커 카메라 설정 조회 (contracts 3.4). Must 단계는 시드(db/seed-base)의 카메라·영역으로 응답한다.
 */
@Service
public class CameraConfigService {

	private final CameraRepository cameraRepository;

	private final ZoneRepository zoneRepository;

	public CameraConfigService(CameraRepository cameraRepository, ZoneRepository zoneRepository) {
		this.cameraRepository = cameraRepository;
		this.zoneRepository = zoneRepository;
	}

	@Transactional(readOnly = true)
	public CameraConfigResponse getConfig(String cameraId) {
		Camera camera = this.cameraRepository.findById(cameraId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		List<Zone> zones = this.zoneRepository.findByCameraId(cameraId);
		return CameraConfigResponse.of(camera, zones);
	}

}
