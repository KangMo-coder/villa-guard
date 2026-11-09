package com.villaguard.clip;

import java.time.OffsetDateTime;

import com.villaguard.common.time.KstTime;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * POST /api/events/{event_id}/clip 워커 클립 업로드 (BE-9, contracts 3.3, openapi uploadClip).
 * 인증은 SecurityConfig 워커 체인(X-Worker-Key)에서 한다.
 * <p>
 * multipart 파트: file(MP4) · clip_started_at · clip_ended_at. 파트가 없거나 시각 형식이 틀리면 400 INVALID_REQUEST,
 * multipart가 아니면 415. 50MB 초과는 GlobalExceptionHandler가 413 PAYLOAD_TOO_LARGE로 응답한다.
 */
@RestController
public class WorkerClipController {

	private final ClipUploadService clipUploadService;

	public WorkerClipController(ClipUploadService clipUploadService) {
		this.clipUploadService = clipUploadService;
	}

	@PostMapping(path = "/api/events/{eventId}/clip", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public ResponseEntity<ClipUploadResult> upload(@PathVariable String eventId,
			@RequestPart("file") MultipartFile file,
			@RequestParam("clip_started_at") @DateTimeFormat(iso = ISO.DATE_TIME) OffsetDateTime clipStartedAt,
			@RequestParam("clip_ended_at") @DateTimeFormat(iso = ISO.DATE_TIME) OffsetDateTime clipEndedAt) {
		ClipUploadRules.validate(file, clipStartedAt, clipEndedAt);
		this.clipUploadService.upload(eventId, file, KstTime.fromApi(clipStartedAt), KstTime.fromApi(clipEndedAt));
		return ResponseEntity.status(HttpStatus.CREATED).body(new ClipUploadResult(eventId, true));
	}

	/** openapi ClipUploadResult. clip_ready는 항상 true */
	public record ClipUploadResult(String eventId, boolean clipReady) {
	}

}
