package com.villaguard.resident;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventRepository;
import com.villaguard.event.EventViewRepository;
import com.villaguard.event.UnitEventStatus;
import com.villaguard.event.UnitEventStatusReader;
import com.villaguard.security.AuthUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * U03 내 세대 이벤트 목록. 읽기만 하며 열람·응답·신고는 기록하지 않는다(BE-10).
 * 한 페이지를 쿼리 최대 6번으로 만든다: 이벤트, 개수, 세대 응답, 신고, 판정, 본인 열람.
 */
@Service
public class MyEventService {

	/** 최신순 (api-conventions 5장). 같은 시각이면 id 순으로 고정 */
	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("startedAt"), Sort.Order.desc("id"));

	private final EventRepository eventRepository;

	private final EventViewRepository eventViewRepository;

	private final UnitEventStatusReader statusReader;

	public MyEventService(EventRepository eventRepository, EventViewRepository eventViewRepository,
			UnitEventStatusReader statusReader) {
		this.eventRepository = eventRepository;
		this.eventViewRepository = eventViewRepository;
		this.statusReader = statusReader;
	}

	@Transactional(readOnly = true)
	public PageResponse<MyEventItem> list(MyEventFilter filter, AuthUser resident, int page, int size) {
		if (resident == null || !resident.isResident() || resident.unitId() == null) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
		LocalDateTime from = KstTime.fromApi(filter.from());
		LocalDateTime to = KstTime.fromApi(filter.to());
		if (from != null && to != null && !from.isBefore(to)) {
			throw ApiException.invalid("to", "끝 시각은 시작 시각보다 뒤여야 해요.");
		}
		List<EventLevel> levels = orAll(filter.levels(), EventLevel.values());
		List<EventAction> actions = orAll(filter.actions(), EventAction.values());

		Page<Event> events = this.eventRepository.searchForUnit(resident.unitId(), from, to, levels, actions,
				filter.viewed(), resident.userId(), filter.unanswered(), PageQuery.of(page, size, NEWEST_FIRST));

		// 응답·신고·판정·열람은 페이지 단위로 한 번씩만 조회 (N+1 방지)
		List<String> eventIds = events.stream().map(Event::getId).toList();
		Map<String, UnitEventStatus> statuses = this.statusReader.read(resident.unitId(), eventIds);
		Set<String> viewed = eventIds.isEmpty() ? Set.of()
				: new HashSet<>(this.eventViewRepository.findViewedEventIds(resident.userId(), eventIds));

		List<MyEventItem> items = events.stream()
			.map((e) -> MyEventItem.of(e, viewed.contains(e.getId()), statuses.get(e.getId())))
			.toList();
		return PageResponse.of(events, items);
	}

	private static <T> List<T> orAll(List<T> selected, T[] all) {
		return (selected == null || selected.isEmpty()) ? Arrays.asList(all) : selected;
	}

}
