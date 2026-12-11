package com.villaguard.camera.heartbeat;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 워커 heartbeat 수신·저장 (contracts 3.5, tables.md 3.5).
 * <p>
 * last_heartbeat_at은 서버가 받은 시각이다(본문에 보낸 시각이 없고, "heartbeat가 5분 넘게 안 옴"은 서버 기준으로만 판단할 수 있음).
 * 끊김 판단과 장애 상태(health_status·down_reason·health_changed_at)는 여기서 바꾸지 않는다.
 * <p>
 * 프레임 시각이 서버 시각보다 미래이거나 저장된 값보다 과거여도 받은 대로 저장한다. 재생 모드와 --speed 시연에서는 워커가 영상 시간
 * 기준 시각을 보내기 때문이다.
 */
@Service
public class CameraHeartbeatService {

	private final CameraHeartbeatRepository repository;

	private final Clock clock;

	public CameraHeartbeatService(CameraHeartbeatRepository repository, Clock clock) {
		this.repository = repository;
		this.clock = clock;
	}

	/**
	 * @throws ApiException 없는 카메라면 404 NOT_FOUND
	 */
	@Transactional
	public void receive(String cameraId, HeartbeatRequest request) {
		LocalDateTime now = LocalDateTime.now(this.clock).truncatedTo(ChronoUnit.SECONDS);
		LocalDateTime lastFrameAt = (request.lastFrameAt() == null) ? null : KstTime.fromApi(request.lastFrameAt());
		int updated = this.repository.applyHeartbeat(cameraId, now, lastFrameAt, request.fpsForDb(),
				request.workerVersion());
		if (updated == 0) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
	}

}
