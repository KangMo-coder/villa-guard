package com.villaguard.camera.heartbeat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * POST /api/cameras/{camera_id}/heartbeat 요청 본문 (contracts 3.5, openapi Heartbeat).
 * <ul>
 * <li>last_frame_at·fps는 첫 프레임 전이면 null. 필드가 없을 때도 null과 같게 본다</li>
 * <li>둘 중 하나만 null이어도 막지 않고 받은 그대로 저장한다. 막으면 워커는 실패 로그를 처음 한 번만 남겨서 heartbeat가 조용히
 * 끊긴다</li>
 * <li>fps 범위·worker_version 길이는 DB 컬럼(last_fps DECIMAL(5,2), worker_version VARCHAR(30))에 맞춘다</li>
 * </ul>
 */
public record HeartbeatRequest(
		OffsetDateTime lastFrameAt,
		@DecimalMin(value = "0", message = "0 이상이어야 합니다")
		@DecimalMax(value = "999.99", message = "999.99 이하여야 합니다") BigDecimal fps,
		@NotBlank(message = "필수 값입니다") @Size(max = 30, message = "30자 이하여야 합니다") String workerVersion) {

	/** DB에 넣을 fps. 소수 둘째 자리로 반올림, 없으면 null */
	public BigDecimal fpsForDb() {
		return (this.fps == null) ? null : this.fps.setScale(2, RoundingMode.HALF_UP);
	}

}
