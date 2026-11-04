package com.villaguard.operator;

import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * /api/operator/zones: A06 감시영역 조회·생성·수정 (Should). OPERATOR만.
 * 삭제 API는 두지 않는다. event.zone_id FK 때문에 이벤트가 생긴 영역은 지울 수 없다(api-conventions 9장).
 * 워커는 이 API가 아니라 GET /api/cameras/{camera_id}/config로 영역을 읽는다.
 */
@RestController
public class OperatorZoneController {

	private final ZoneService zoneService;

	public OperatorZoneController(ZoneService zoneService) {
		this.zoneService = zoneService;
	}

	@GetMapping("/api/operator/zones")
	public PageResponse<ZoneResponse> list(@RequestParam(name = "camera_id", required = false) String cameraId,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PageQuery.DEFAULT_SIZE) int size) {
		PageQuery.validate(page, size);
		return this.zoneService.list(cameraId, page, size);
	}

	@GetMapping("/api/operator/zones/{zoneId}")
	public ZoneResponse get(@PathVariable String zoneId) {
		return this.zoneService.get(zoneId);
	}

	@PostMapping("/api/operator/zones")
	@ResponseStatus(HttpStatus.CREATED)
	public ZoneResponse create(@Valid @RequestBody ZoneCreateRequest request) {
		// 여러 칸을 함께 보는 규칙(프레임 범위, 유형별 도어락·세대)은 @Valid를 통과한 뒤 확인
		ZoneRules.check(request);
		return this.zoneService.create(request);
	}

	@PutMapping("/api/operator/zones/{zoneId}")
	public ZoneResponse update(@PathVariable String zoneId, @Valid @RequestBody ZoneUpdateRequest request) {
		ZoneRules.check(request);
		return this.zoneService.update(zoneId, request);
	}

}
