package com.villaguard.operator;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;

/**
 * A07 필터 (화면 정의서 v0.6: 기간·영역 유형·세대·등급·행동·열람). 모두 선택이며 null·빈 목록이면 걸지 않는다.
 *
 * @param from 감지 시각(started_at) 시작, 포함
 * @param to 감지 시각 끝, 포함하지 않음 (U03과 같음)
 * @param unitId 이 세대에 매핑된 영역의 이벤트만. 공용 영역 이벤트는 빠진다.
 *               이벤트 당시가 아니라 현재 zone_unit 기준이다(대상 세대를 바꾸면 지난 이벤트도 바뀐 기준으로 걸러짐)
 * @param viewed 운영자 본인 열람 여부
 */
public record OperatorEventFilter(OffsetDateTime from, OffsetDateTime to, ZoneType zoneType, Long unitId,
		List<EventLevel> levels, List<EventAction> actions, Boolean viewed) {

}
