package com.villaguard.operator;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.villaguard.camera.ZoneUnitRepository;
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
import com.villaguard.event.FpReport;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.OperatorVerdictRepository;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UserResponse;
import com.villaguard.event.UserResponseRepository;
import com.villaguard.event.VerdictType;
import com.villaguard.security.AuthUser;
import com.villaguard.user.UnitRef;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A07 운영자 이벤트 조회·확인 처리 (Should, D-08).
 * 상세·열람 기록은 GET /api/events/{event_id}(BE-10)가 맡고, 판정은 A08과 같은 /verdict를 쓴다.
 */
@Service
public class OperatorEventService {

	/** 최신순 (api-conventions 5장). 같은 시각이면 id 순으로 고정 */
	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("startedAt"), Sort.Order.desc("id"));

	private final EventRepository eventRepository;

	private final ZoneUnitRepository zoneUnitRepository;

	private final UserResponseRepository userResponseRepository;

	private final FpReportRepository fpReportRepository;

	private final OperatorVerdictRepository verdictRepository;

	private final EventViewRepository eventViewRepository;

	private final UserRepository userRepository;

	public OperatorEventService(EventRepository eventRepository, ZoneUnitRepository zoneUnitRepository,
			UserResponseRepository userResponseRepository, FpReportRepository fpReportRepository,
			OperatorVerdictRepository verdictRepository, EventViewRepository eventViewRepository,
			UserRepository userRepository) {
		this.eventRepository = eventRepository;
		this.zoneUnitRepository = zoneUnitRepository;
		this.userResponseRepository = userResponseRepository;
		this.fpReportRepository = fpReportRepository;
		this.verdictRepository = verdictRepository;
		this.eventViewRepository = eventViewRepository;
		this.userRepository = userRepository;
	}

	@Transactional(readOnly = true)
	public PageResponse<OperatorEventItem> list(OperatorEventFilter filter, AuthUser operator, int page, int size) {
		LocalDateTime from = KstTime.fromApi(filter.from());
		LocalDateTime to = KstTime.fromApi(filter.to());
		if (from != null && to != null && !from.isBefore(to)) {
			throw ApiException.invalid("to", "끝 시각은 시작 시각보다 뒤여야 해요.");
		}
		List<EventLevel> levels = orAll(filter.levels(), EventLevel.values());
		List<EventAction> actions = orAll(filter.actions(), EventAction.values());

		Page<Event> events = this.eventRepository.searchForOperator(from, to, filter.zoneType(), filter.unitId(),
				levels, actions, filter.viewed(), operator.userId(), PageQuery.of(page, size, NEWEST_FIRST));

		// 대상 세대·응답·신고·판정·열람은 페이지 단위로 한 번씩만 조회 (N+1 방지)
		List<String> eventIds = events.stream().map(Event::getId).toList();
		List<String> zoneIds = events.stream().map((e) -> e.getZone().getId()).distinct().toList();
		Map<String, List<UnitRef>> units = this.zoneUnitRepository.findUnitRefsByZoneIds(zoneIds);
		Map<String, ResponseType> responses = eventIds.isEmpty() ? Map.of()
				: this.userResponseRepository.findCurrentByEventIdIn(eventIds)
					.stream()
					.collect(Collectors.toMap((r) -> r.getEvent().getId(), UserResponse::getResponse));
		Map<String, ReportStatus> reports = eventIds.isEmpty() ? Map.of()
				: this.fpReportRepository.findByEvent_IdIn(eventIds)
					.stream()
					.collect(Collectors.toMap((r) -> r.getEvent().getId(), FpReport::getStatus));
		Map<String, VerdictType> verdicts = eventIds.isEmpty() ? Map.of()
				: this.verdictRepository.findByEvent_IdIn(eventIds)
					.stream()
					.collect(Collectors.toMap((v) -> v.getEvent().getId(), OperatorVerdict::getVerdict));
		Set<String> viewed = eventIds.isEmpty() ? Set.of()
				: new HashSet<>(this.eventViewRepository.findViewedEventIds(operator.userId(), eventIds));

		List<OperatorEventItem> items = events.stream()
			.map((e) -> OperatorEventItem.of(e, units.getOrDefault(e.getZone().getId(), List.of()),
					viewed.contains(e.getId()), responses.get(e.getId()), reports.get(e.getId()),
					verdicts.get(e.getId())))
			.toList();
		return PageResponse.of(events, items);
	}

	/**
	 * 운영자 확인 처리. 이미 확인한 이벤트면 처음 확인한 시각·사람을 그대로 돌려준다(멱등, 다시 눌러도 200).
	 * 주민 확인 상태(응답)와는 별개다(D-08). 이벤트 행을 잠가 판정·주민 응답(BE-10)과 같은 순서로 처리한다.
	 */
	@Transactional
	public CheckResult check(String eventId, AuthUser operator) {
		if (operator == null || !operator.isOperator()) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
		Event event = this.eventRepository.findByIdForUpdate(eventId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		User operatorUser = this.userRepository.getReferenceById(operator.userId());
		event.markChecked(operatorUser, KstTime.now());
		return new CheckResult(event.getId(), KstTime.toApi(event.getOperatorCheckedAt()),
				event.getOperatorCheckedBy().getId());
	}

	private static <T> List<T> orAll(List<T> selected, T[] all) {
		return (selected == null || selected.isEmpty()) ? Arrays.asList(all) : selected;
	}

	/**
	 * 확인 처리 응답 (openapi OperatorCheckResult).
	 *
	 * @param operatorCheckedBy 처음 확인한 운영자
	 */
	public record CheckResult(String eventId, OffsetDateTime operatorCheckedAt, Long operatorCheckedBy) {

	}

}
