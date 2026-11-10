package com.villaguard.clip;

import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/clips/{event_id}?expires=&amp;signature= 로컬 개발용 클립 재생 (openapi streamClip).
 * &lt;video src&gt;가 헤더를 못 붙여서 JWT 대신 서명 쿼리로 확인한다. SecurityConfig.PUBLIC_API에 들어 있다.
 * <p>
 * Resource를 200으로 돌려주면 Spring MVC가 Range 요청에 206(일부)으로 응답한다(브라우저 탐색용).
 * 다시 올린 클립이 이전 것으로 보이지 않게 브라우저 캐시에 남기지 않는다(no-store).
 */
@RestController
public class ClipPlaybackController {

	static final MediaType VIDEO_MP4 = MediaType.parseMediaType("video/mp4");

	private final ClipPlaybackService clipPlaybackService;

	public ClipPlaybackController(ClipPlaybackService clipPlaybackService) {
		this.clipPlaybackService = clipPlaybackService;
	}

	@GetMapping("/api/clips/{eventId}")
	public ResponseEntity<Resource> stream(@PathVariable String eventId, @RequestParam long expires,
			@RequestParam String signature) {
		Resource clip = this.clipPlaybackService.open(eventId, expires, signature);
		return ResponseEntity.ok().contentType(VIDEO_MP4).cacheControl(CacheControl.noStore()).body(clip);
	}

}
