package com.villaguard.event;

import com.villaguard.event.EventIngestService.CreateResult;
import com.villaguard.event.dto.WorkerEventAck;
import com.villaguard.event.dto.WorkerEventCreateRequest;
import com.villaguard.event.dto.WorkerEventResponse;
import com.villaguard.event.dto.WorkerEventUpdateRequest;
import jakarta.validation.Valid;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 워커 이벤트 API (contracts 3.1·3.2). 인증은 SecurityConfig 워커 체인(X-Worker-Key)에서 한다.
 */
@RestController
public class WorkerEventController {

	private final EventIngestService eventIngestService;

	public WorkerEventController(EventIngestService eventIngestService) {
		this.eventIngestService = eventIngestService;
	}

	/**
	 * POST /api/events: 새로 만들면 201, 같은 event_id면 200. 본문은 둘 다 {event_id, status}.
	 * <p>
	 * 같은 event_id가 동시에 들어와 PK가 겹치면 저장 트랜잭션은 롤백된다. 그 바깥인 여기서 예외를 잡아
	 * 새 트랜잭션으로 다시 조회하고, 먼저 저장된 이벤트가 있으면 재전송으로 보고 200을 돌려준다.
	 * 이벤트가 없으면(다른 제약 위반) 예외를 그대로 던진다.
	 */
	@PostMapping("/api/events")
	public ResponseEntity<WorkerEventAck> create(@Valid @RequestBody WorkerEventCreateRequest request) {
		try {
			CreateResult result = this.eventIngestService.create(request);
			return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.ack());
		}
		catch (DataIntegrityViolationException e) {
			WorkerEventAck existing = this.eventIngestService.findAck(request.eventId()).orElseThrow(() -> e);
			return ResponseEntity.ok(existing);
		}
	}

	/**
	 * PATCH /api/events/{event_id}: 종료·confidence 갱신·CAUTION → SUSPECT 등급 상향. 200과 갱신된 이벤트.
	 * 필드끼리의 규칙(빈 본문, action만, level은 SUSPECT만)을 먼저 확인한다.
	 */
	@PatchMapping("/api/events/{eventId}")
	public WorkerEventResponse update(@PathVariable String eventId,
			@Valid @RequestBody WorkerEventUpdateRequest request) {
		request.requireValid();
		return this.eventIngestService.update(eventId, request);
	}

}
