package com.villaguard.event.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.error.ErrorResponse.FieldError;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;

/**
 * PATCH /api/events/{event_id} 요청 본문 (contracts 3.2, openapi WorkerEventUpdate). 바꿀 필드만 보낸다.
 * null로 온 필드는 보내지 않은 것으로 본다.
 * 저장된 이벤트와 비교하는 규칙(종료 여부, 현재 등급, started_at 순서)은 EventIngestService에서 확인한다.
 */
public record WorkerEventUpdateRequest(OffsetDateTime endedAt,
		@DecimalMin(value = "0", message = "0 이상이어야 합니다") @DecimalMax(value = "1",
				message = "1 이하여야 합니다") BigDecimal confidence,
		EventLevel level, EventAction action) {

	/**
	 * 필드끼리의 규칙 (openapi minProperties: 1, dependentRequired action → level, level const SUSPECT).
	 * 어기면 400 INVALID_REQUEST.
	 */
	public void requireValid() {
		if (this.endedAt == null && this.confidence == null && this.level == null && this.action == null) {
			throw new ApiException(ErrorCode.INVALID_REQUEST, "바꿀 값이 없습니다");
		}
		if (this.action != null && this.level == null) {
			throw ApiException.invalid(List.of(new FieldError("action", "level과 함께만 보낼 수 있습니다")));
		}
		if (this.level != null && this.level != EventLevel.SUSPECT) {
			throw ApiException.invalid(List.of(new FieldError("level", "SUSPECT만 보낼 수 있습니다 (등급은 올리기만 함)")));
		}
	}

}
