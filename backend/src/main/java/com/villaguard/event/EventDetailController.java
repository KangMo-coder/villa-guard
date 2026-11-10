package com.villaguard.event;

import com.villaguard.event.dto.EventDetail;
import com.villaguard.security.AuthUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/events/{event_id}: 이벤트 상세 (U04·A07·A08 공용, BE-10).
 * 보안 설정은 로그인만 확인하고 세대 권한은 서비스에서 확인한다. 같은 경로의 PATCH는 워커용(WorkerEventController).
 */
@RestController
public class EventDetailController {

	private final EventDetailService eventDetailService;

	public EventDetailController(EventDetailService eventDetailService) {
		this.eventDetailService = eventDetailService;
	}

	@GetMapping("/api/events/{eventId}")
	public EventDetail get(@PathVariable String eventId, @AuthenticationPrincipal AuthUser authUser) {
		return this.eventDetailService.get(eventId, authUser);
	}

}
