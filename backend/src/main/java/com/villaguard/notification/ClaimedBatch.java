package com.villaguard.notification;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 발송 작업자가 가져와 예약한 알림 묶음.
 *
 * @param ids 가져온 알림 id (next_attempt_at, id 순)
 * @param reservedUntil 예약 시각. 각 행의 next_attempt_at을 이 값으로 바꿔 두었고, 결과를 기록할 때 이 값이 그대로인지 비교한다.
 * 컬럼(DATETIME, 초 단위)과 같은 정밀도로 잘라 둔 값이다. 가져온 행이 없으면 null
 */
public record ClaimedBatch(List<Long> ids, LocalDateTime reservedUntil) {

	public boolean isEmpty() {
		return this.ids.isEmpty();
	}

}
