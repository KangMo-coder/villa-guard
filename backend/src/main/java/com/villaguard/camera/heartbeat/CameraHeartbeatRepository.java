package com.villaguard.camera.heartbeat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.villaguard.camera.Camera;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * 카메라 수신 상태 컬럼만 바꾸는 저장소 (contracts 3.5, tables.md 3.5).
 * <p>
 * Camera 엔티티를 읽어 고치지 않고 UPDATE 한 문장으로 바꾼다. 영역 수정(A06)이 같은 카메라의 config_updated_at을 바꾸는 것과
 * 겹쳐도 heartbeat가 영역 쪽 컬럼을 덮어쓰지 않게 하려고 필요한 컬럼만 쓴다.
 */
public interface CameraHeartbeatRepository extends Repository<Camera, String> {

	/**
	 * heartbeat 하나를 반영한다. 바꾼 행 수(없는 카메라면 0)를 돌려준다.
	 * <ul>
	 * <li>last_frame_at: 값이 오면 그 값(저장된 값보다 과거여도), null이면 이전 값 유지 (워커 재시작)</li>
	 * <li>null_frame_since: 값이 오면 지움. null이 왔고 프레임을 받은 적이 없으면 처음 받은 시각을 유지하거나 지금으로 채움.
	 * 프레임을 받은 적이 있으면 그대로(마지막 프레임 시각으로 판단)</li>
	 * </ul>
	 * MySQL은 SET을 왼쪽부터 처리하고 뒤 식은 앞에서 바뀐 값을 본다. 그래서 null_frame_since를 last_frame_at보다 먼저 둔다.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
			UPDATE camera
			SET last_heartbeat_at = :now,
			    null_frame_since = CASE
			        WHEN :lastFrameAt IS NOT NULL THEN NULL
			        WHEN last_frame_at IS NULL THEN COALESCE(null_frame_since, :now)
			        ELSE null_frame_since
			    END,
			    last_frame_at = COALESCE(:lastFrameAt, last_frame_at),
			    last_fps = :fps,
			    worker_version = :workerVersion
			WHERE id = :cameraId
			""")
	int applyHeartbeat(@Param("cameraId") String cameraId, @Param("now") LocalDateTime now,
			@Param("lastFrameAt") LocalDateTime lastFrameAt, @Param("fps") BigDecimal fps,
			@Param("workerVersion") String workerVersion);

}
