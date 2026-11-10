package com.villaguard.event;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.villaguard.camera.ZoneUnitRepository;
import com.villaguard.clip.ClipUrlIssuer;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.dto.EventDetail;
import com.villaguard.security.AuthUser;
import com.villaguard.user.UnitRef;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * U04·A07·A08 이벤트 상세 (openapi getEvent, BE-10). 주민·운영자가 같이 쓴다.
 * <ul>
 * <li>RESIDENT: 우리 세대에 매핑된 세대 전용 영역 이벤트만 ({@link ResidentEventAccess}). 아니면 403</li>
 * <li>OPERATOR: 모든 이벤트</li>
 * <li>호출하면 그 사용자의 열람 기록을 남긴다 (D-08). 확인 상태(응답)는 바꾸지 않는다</li>
 * </ul>
 * 이벤트 행을 잠그지 않는다. 응답·신고와 동시에 와도 커밋된 값 중 하나를 읽을 뿐이고, 열람 기록은 다른 표다.
 */
@Service
public class EventDetailService {

	private final EventRepository eventRepository;

	private final EventViewRepository eventViewRepository;

	private final ZoneUnitRepository zoneUnitRepository;

	private final UnitEventStatusReader statusReader;

	private final UserResponseRepository userResponseRepository;

	private final FpReportRepository fpReportRepository;

	private final OperatorVerdictRepository verdictRepository;

	private final ResidentEventAccess residentEventAccess;

	private final ClipUrlIssuer clipUrlIssuer;

	private final Clock clock;

	public EventDetailService(EventRepository eventRepository, EventViewRepository eventViewRepository,
			ZoneUnitRepository zoneUnitRepository, UnitEventStatusReader statusReader,
			UserResponseRepository userResponseRepository, FpReportRepository fpReportRepository,
			OperatorVerdictRepository verdictRepository, ResidentEventAccess residentEventAccess,
			ClipUrlIssuer clipUrlIssuer, Clock clock) {
		this.eventRepository = eventRepository;
		this.eventViewRepository = eventViewRepository;
		this.zoneUnitRepository = zoneUnitRepository;
		this.statusReader = statusReader;
		this.userResponseRepository = userResponseRepository;
		this.fpReportRepository = fpReportRepository;
		this.verdictRepository = verdictRepository;
		this.residentEventAccess = residentEventAccess;
		this.clipUrlIssuer = clipUrlIssuer;
		this.clock = clock;
	}

	@Transactional
	public EventDetail get(String eventId, AuthUser viewer) {
		if (viewer == null || !(viewer.isResident() || viewer.isOperator())) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
		Event event = this.eventRepository.findById(eventId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		boolean operatorView = viewer.isOperator();
		if (!operatorView) {
			this.residentEventAccess.check(viewer, event);
		}

		// 권한 확인을 통과한 뒤에만 열람 기록 (403·404는 남기지 않음)
		this.eventViewRepository.recordView(eventId, viewer.userId(), now());
		EventView view = this.eventViewRepository.findByIdForUpdate(new EventViewId(eventId, viewer.userId()))
			.orElseThrow(() -> new IllegalStateException("열람 기록을 저장했는데 읽을 수 없음: " + eventId));

		String zoneId = event.getZone().getId();
		List<UnitRef> units = this.zoneUnitRepository.findUnitRefsByZoneIds(List.of(zoneId))
			.getOrDefault(zoneId, List.of());
		ClipUrlIssuer.ClipUrl clipUrl = this.clipUrlIssuer.issue(event).orElse(null);

		if (operatorView) {
			// 운영자: 이벤트 기준 현재 응답(A07 목록과 같음), 판정은 항상
			UserResponse current = first(this.userResponseRepository.findCurrentByEventIdIn(List.of(eventId)));
			FpReport report = this.fpReportRepository.findByEvent_Id(eventId).orElse(null);
			OperatorVerdict verdict = first(this.verdictRepository.findByEvent_IdIn(List.of(eventId)));
			return EventDetail.of(event, units, view, current, report, verdict, clipUrl, true);
		}
		// 주민: U03 목록과 같은 기준 (응답은 세대 기준, 신고는 이벤트 기준, 판정은 신고가 있을 때만)
		UnitEventStatus status = this.statusReader.read(viewer.unitId(), List.of(eventId)).get(eventId);
		return EventDetail.of(event, units, view, status.currentResponse(), status.report(), status.visibleVerdict(),
				clipUrl, false);
	}

	/** 지금 한국 시간, 초 단위 (ClockConfig의 Clock 빈) */
	private LocalDateTime now() {
		return LocalDateTime.ofInstant(this.clock.instant(), KstTime.ZONE).truncatedTo(ChronoUnit.SECONDS);
	}

	private static <T> T first(List<T> rows) {
		return rows.isEmpty() ? null : rows.get(0);
	}

}
