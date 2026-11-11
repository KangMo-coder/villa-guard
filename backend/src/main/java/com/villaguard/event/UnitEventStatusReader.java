package com.villaguard.event;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 세대 기준 응답·신고·판정 상태를 이벤트 여러 건에 대해 한 번에 읽는다 (쿼리 3번, N+1 없음).
 * 기준은 {@link UnitEventStatus}. U04 상세는 이벤트 1건을 넘겨 같은 값을 쓴다.
 * 읽기만 하며 열람·응답·신고 기록은 하지 않는다.
 */
@Component
public class UnitEventStatusReader {

	private final UserResponseRepository userResponseRepository;

	private final FpReportRepository fpReportRepository;

	private final OperatorVerdictRepository verdictRepository;

	public UnitEventStatusReader(UserResponseRepository userResponseRepository, FpReportRepository fpReportRepository,
			OperatorVerdictRepository verdictRepository) {
		this.userResponseRepository = userResponseRepository;
		this.fpReportRepository = fpReportRepository;
		this.verdictRepository = verdictRepository;
	}

	/**
	 * @param unitId 보는 세대
	 * @param eventIds 이벤트 id. 그 세대에서 볼 수 있는 이벤트인지는 부르는 쪽에서 확인한다
	 * @return 이벤트 id → 상태. 넘긴 id는 모두 들어 있고 기록이 없으면 {@link UnitEventStatus#EMPTY}
	 */
	@Transactional(readOnly = true)
	public Map<String, UnitEventStatus> read(long unitId, Collection<String> eventIds) {
		if (eventIds.isEmpty()) {
			return Map.of();
		}
		Map<String, UserResponse> responses = byEventId(
				this.userResponseRepository.findUnitCurrentByEventIdIn(unitId, eventIds), (r) -> r.getEvent().getId());
		Map<String, FpReport> reports = byEventId(this.fpReportRepository.findByEvent_IdIn(eventIds),
				(r) -> r.getEvent().getId());
		Map<String, OperatorVerdict> verdicts = byEventId(this.verdictRepository.findByEvent_IdIn(eventIds),
				(v) -> v.getEvent().getId());

		Map<String, UnitEventStatus> result = new HashMap<>();
		for (String eventId : eventIds) {
			result.put(eventId,
					new UnitEventStatus(responses.get(eventId), reports.get(eventId), verdicts.get(eventId)));
		}
		return result;
	}

	private static <T> Map<String, T> byEventId(List<T> rows, Function<T, String> eventId) {
		return rows.stream().collect(Collectors.toMap(eventId, Function.identity()));
	}

}
