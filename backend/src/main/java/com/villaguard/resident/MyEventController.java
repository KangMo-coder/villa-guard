package com.villaguard.resident;

import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.security.AuthUser;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * U03 GET /api/me/events: 내 세대 이벤트 목록. RESIDENT만 (/api/me/** 보안 설정).
 * 쿼리 이름은 A07(GET /api/operator/events)과 같다(from·to·level·action·viewed).
 * Pageable을 받지 않고 page·size만 받는다. 정렬은 서비스가 고정한 감지 시각 최신순만 쓴다.
 */
@RestController
public class MyEventController {

	private final MyEventService myEventService;

	public MyEventController(MyEventService myEventService) {
		this.myEventService = myEventService;
	}

	@GetMapping("/api/me/events")
	public PageResponse<MyEventItem> list(@AuthenticationPrincipal AuthUser authUser,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
			@RequestParam(name = "level", required = false) List<EventLevel> levels,
			@RequestParam(name = "action", required = false) List<EventAction> actions,
			@RequestParam(required = false) Boolean viewed, @RequestParam(defaultValue = "false") boolean unanswered,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PageQuery.DEFAULT_SIZE) int size) {
		PageQuery.validate(page, size);
		return this.myEventService.list(new MyEventFilter(from, to, levels, actions, viewed, unanswered), authUser, page, size);
	}

}
