package com.villaguard.operator;

import com.villaguard.camera.Camera;
import com.villaguard.camera.CameraRepository;
import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.user.Unit;
import com.villaguard.user.UnitRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 카메라·세대 조회 (A06 선택 목록). id 순.
 */
@Service
public class OperatorCatalogService {

	private static final Sort BY_ID = Sort.by(Sort.Order.asc("id"));

	private final CameraRepository cameraRepository;

	private final UnitRepository unitRepository;

	public OperatorCatalogService(CameraRepository cameraRepository, UnitRepository unitRepository) {
		this.cameraRepository = cameraRepository;
		this.unitRepository = unitRepository;
	}

	@Transactional(readOnly = true)
	public PageResponse<CatalogItems.CameraItem> cameras(int page, int size) {
		Page<Camera> cameras = this.cameraRepository.findAll(PageQuery.of(page, size, BY_ID));
		return PageResponse.of(cameras, cameras.stream().map(CatalogItems.CameraItem::from).toList());
	}

	@Transactional(readOnly = true)
	public PageResponse<CatalogItems.UnitItem> units(int page, int size) {
		Page<Unit> units = this.unitRepository.findAll(PageQuery.of(page, size, BY_ID));
		return PageResponse.of(units, units.stream().map(CatalogItems.UnitItem::from).toList());
	}

}
