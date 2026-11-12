package com.villaguard.resident;

import com.villaguard.event.UserResponse;
import com.villaguard.event.dto.EventDetail.CurrentResponse;

/**
 * U04 응답 저장 결과 (openapi ResponseResult). 응답을 저장했으므로 확인 완료, 신고 전이라 잠기지 않음.
 */
public record ResponseResult(String eventId, boolean confirmed, CurrentResponse currentResponse,
		boolean responseLocked) {

	static ResponseResult of(UserResponse saved) {
		return new ResponseResult(saved.getEvent().getId(), true, CurrentResponse.from(saved), false);
	}

}
