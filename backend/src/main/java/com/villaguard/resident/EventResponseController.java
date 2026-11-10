package com.villaguard.resident;

import com.villaguard.security.AuthUser;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 이벤트에 대한 주민 행동 (BE-10). RESIDENT만(SecurityConfig), 응답 201.
 * <ul>
 * <li>POST /api/events/{event_id}/response: U04 응답 저장 (SUSPICIOUS·UNSURE)</li>
 * <li>POST /api/events/{event_id}/report: U05 오탐 신고 (NORMAL 응답 + 신고)</li>
 * </ul>
 */
@RestController
public class EventResponseController {

	private final EventResponseService eventResponseService;

	public EventResponseController(EventResponseService eventResponseService) {
		this.eventResponseService = eventResponseService;
	}

	@PostMapping("/api/events/{eventId}/response")
	@ResponseStatus(HttpStatus.CREATED)
	public ResponseResult respond(@PathVariable String eventId, @AuthenticationPrincipal AuthUser authUser,
			@Valid @RequestBody ResponseRequest request) {
		return this.eventResponseService.respond(eventId, authUser, request);
	}

	@PostMapping("/api/events/{eventId}/report")
	@ResponseStatus(HttpStatus.CREATED)
	public ReportResult report(@PathVariable String eventId, @AuthenticationPrincipal AuthUser authUser,
			@Valid @RequestBody ReportRequest request) {
		return this.eventResponseService.report(eventId, authUser, request);
	}

}
