package com.villaguard.event.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * POST /api/events 요청 본문 (contracts 3.1, openapi WorkerEventCreate).
 * <ul>
 * <li>event_id는 DB CHECK(ck_event_id_format)와 같은 소문자 UUID v4만 받는다. 바꿔서 저장하지 않는다
 * (워커가 이후 PATCH를 원래 id로 보내므로)</li>
 * <li>ended_at·clip_url은 받지 않는다. 와도 이 레코드에 필드가 없어 무시된다</li>
 * <li>debug는 검증하지 않고 JSON 원문 그대로 저장한다</li>
 * </ul>
 */
public record WorkerEventCreateRequest(
		@NotNull(message = "필수 값입니다") @Pattern(regexp = UUID_V4, message = "소문자 UUID v4여야 합니다") String eventId,
		@NotBlank(message = "필수 값입니다") @Size(max = 64, message = "64자 이하여야 합니다") String cameraId,
		@NotBlank(message = "필수 값입니다") @Size(max = 64, message = "64자 이하여야 합니다") String zoneId,
		@NotNull(message = "필수 값입니다") EventLevel level,
		@NotNull(message = "필수 값입니다") EventAction action,
		@NotNull(message = "필수 값입니다") OffsetDateTime startedAt,
		@NotNull(message = "필수 값입니다") @DecimalMin(value = "0", message = "0 이상이어야 합니다")
		@DecimalMax(value = "1", message = "1 이하여야 합니다") BigDecimal confidence,
		@NotBlank(message = "필수 값입니다") @Size(max = 50, message = "50자 이하여야 합니다") String modelVersion,
		JsonNode debug) {

	/** DB CHECK ck_event_id_format과 같은 식 */
	public static final String UUID_V4 = "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$";

	/** debug를 DB JSON 컬럼에 넣을 문자열로. 없거나 JSON null이면 null */
	public String debugJson() {
		return (this.debug == null || this.debug.isNull()) ? null : this.debug.toString();
	}

}
