package com.villaguard.operator;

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
 * POST /api/operator/events/{event_id}/verdict: 판정·근거 저장 (A08 필수, A07 선택). OPERATOR만, 응답 201.
 */
@RestController
public class VerdictController {

	private final VerdictService verdictService;

	public VerdictController(VerdictService verdictService) {
		this.verdictService = verdictService;
	}

	@PostMapping("/api/operator/events/{eventId}/verdict")
	@ResponseStatus(HttpStatus.CREATED)
	public VerdictResult create(@PathVariable String eventId, @AuthenticationPrincipal AuthUser authUser,
			@Valid @RequestBody VerdictRequest request) {
		return this.verdictService.create(eventId, authUser, request);
	}

}
