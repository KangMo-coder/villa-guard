package com.villaguard.operator;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.ZoneType;
import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.security.AuthUser;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A07 운영자 이벤트 조회 (Should). OPERATOR만.
 * <ul>
 * <li>GET /api/operator/events: 목록·필터. 쿼리 이름은 U03(GET /api/me/events)과 맞춘다(from·to·level·action·viewed)</li>
 * <li>POST /api/operator/events/{event_id}/check: 운영자 확인 처리 (본문 없음, 200)</li>
 * </ul>
 */
@RestController
public class OperatorEventController {

	private final OperatorEventService operatorEventService;

	public OperatorEventController(OperatorEventService operatorEventService) {
		this.operatorEventService = operatorEventService;
	}

	@GetMapping("/api/operator/events")
	public PageResponse<OperatorEventItem> list(@AuthenticationPrincipal AuthUser authUser,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
			@RequestParam(name = "zone_type", required = false) ZoneType zoneType,
			@RequestParam(name = "unit_id", required = false) Long unitId,
			@RequestParam(name = "level", required = false) List<EventLevel> levels,
			@RequestParam(name = "action", required = false) List<EventAction> actions,
			@RequestParam(required = false) Boolean viewed, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PageQuery.DEFAULT_SIZE) int size) {
		PageQuery.validate(page, size);
		OperatorEventFilter filter = new OperatorEventFilter(from, to, zoneType, unitId, levels, actions, viewed);
		return this.operatorEventService.list(filter, authUser, page, size);
	}

	@PostMapping("/api/operator/events/{eventId}/check")
	public OperatorEventService.CheckResult check(@PathVariable String eventId,
			@AuthenticationPrincipal AuthUser authUser) {
		return this.operatorEventService.check(eventId, authUser);
	}

}
