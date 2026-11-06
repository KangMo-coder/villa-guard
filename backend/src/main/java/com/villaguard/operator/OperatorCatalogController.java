package com.villaguard.operator;

import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/operator/cameras, GET /api/operator/units: A06 감시영역 설정에서 카메라·대상 세대를 고르는 조회 전용 목록.
 * 같은 경로의 등록·수정(A05·A03·A04)은 Could라 두지 않는다. OPERATOR만.
 */
@RestController
public class OperatorCatalogController {

	private final OperatorCatalogService catalogService;

	public OperatorCatalogController(OperatorCatalogService catalogService) {
		this.catalogService = catalogService;
	}

	@GetMapping("/api/operator/cameras")
	public PageResponse<CatalogItems.CameraItem> cameras(@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PageQuery.DEFAULT_SIZE) int size) {
		PageQuery.validate(page, size);
		return this.catalogService.cameras(page, size);
	}

	@GetMapping("/api/operator/units")
	public PageResponse<CatalogItems.UnitItem> units(@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PageQuery.DEFAULT_SIZE) int size) {
		PageQuery.validate(page, size);
		return this.catalogService.units(page, size);
	}

}
