package com.villaguard.resident;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;

/**
 * U03 목록 필터. 비어 있는 값(null)은 조건을 걸지 않는다.
 *
 * @param from 감지 시각 시작(포함)
 * @param to 감지 시각 끝(포함하지 않음)
 * @param levels 등급 (여러 개면 그중 하나)
 * @param actions 행동 (여러 개면 그중 하나)
 * @param viewed 로그인한 사용자 본인의 열람 여부
 */
public record MyEventFilter(OffsetDateTime from, OffsetDateTime to, List<EventLevel> levels,
		List<EventAction> actions, Boolean viewed, boolean unanswered) {

	public MyEventFilter(OffsetDateTime from, OffsetDateTime to, List<EventLevel> levels,
			List<EventAction> actions, Boolean viewed) {
		this(from, to, levels, actions, viewed, false);
	}

}
