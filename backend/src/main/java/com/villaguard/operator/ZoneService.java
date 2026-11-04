package com.villaguard.operator;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.villaguard.camera.Camera;
import com.villaguard.camera.CameraRepository;
import com.villaguard.camera.Zone;
import com.villaguard.camera.ZoneRepository;
import com.villaguard.camera.ZoneType;
import com.villaguard.camera.ZoneUnit;
import com.villaguard.camera.ZoneUnitRepository;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.common.web.PageQuery;
import com.villaguard.common.web.PageResponse;
import com.villaguard.user.Unit;
import com.villaguard.user.UnitRef;
import com.villaguard.user.UnitRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A06 감시영역 조회·생성·수정 (D-04, D-16, tables.md 1.1 A1·1.2).
 * <ul>
 * <li>입력 규칙은 {@link ZoneRules}, 여기서는 DB를 봐야 하는 규칙(카메라·세대 존재, 같은 건물, A1)을 본다</li>
 * <li>저장하면 camera.config_updated_at을 올려 워커가 다음 조회(5분마다)에서 영역을 교체하게 한다(contracts 3.4)</li>
 * <li><b>삭제 API는 없다.</b> event.zone_id가 zone을 참조하는 FK(fk_event_zone)라 이벤트가 생긴 영역은 지울 수 없다
 * (api-conventions 9장)</li>
 * </ul>
 * <p>
 * 잠금 순서 (BE-4 이벤트 수신: zone 행 FOR UPDATE → event INSERT, READ COMMITTED)
 * <ul>
 * <li>수정: zone 행 FOR UPDATE → zone_unit 교체 → zone·camera UPDATE. BE-4와 같이 zone을 먼저 잡는다</li>
 * <li>생성: camera 행 FOR UPDATE → zone·zone_unit INSERT → camera UPDATE. 새 영역이라 BE-4가 잡을 zone 행이 없다</li>
 * </ul>
 * 격리 수준은 기본값(REPEATABLE READ)을 쓴다.
 */
@Service
public class ZoneService {

	private static final Sort CAMERA_THEN_ID = Sort.by(Sort.Order.asc("camera.id"), Sort.Order.asc("id"));

	private final ZoneRepository zoneRepository;

	private final ZoneUnitRepository zoneUnitRepository;

	private final CameraRepository cameraRepository;

	private final UnitRepository unitRepository;

	private final TransactionTemplate transactionTemplate;

	public ZoneService(ZoneRepository zoneRepository, ZoneUnitRepository zoneUnitRepository,
			CameraRepository cameraRepository, UnitRepository unitRepository,
			PlatformTransactionManager transactionManager) {
		this.zoneRepository = zoneRepository;
		this.zoneUnitRepository = zoneUnitRepository;
		this.cameraRepository = cameraRepository;
		this.unitRepository = unitRepository;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	/**
	 * @param cameraId null이면 모든 카메라의 영역
	 */
	@Transactional(readOnly = true)
	public PageResponse<ZoneResponse> list(String cameraId, int page, int size) {
		Page<Zone> zones = (cameraId == null)
				? this.zoneRepository.findAll(PageQuery.of(page, size, CAMERA_THEN_ID))
				: this.zoneRepository.findByCamera_Id(cameraId, PageQuery.of(page, size, CAMERA_THEN_ID));
		Map<String, List<UnitRef>> units = this.zoneUnitRepository
			.findUnitRefsByZoneIds(zones.stream().map(Zone::getId).toList());
		return PageResponse.of(zones,
				zones.stream().map((z) -> ZoneResponse.of(z, units.getOrDefault(z.getId(), List.of()))).toList());
	}

	@Transactional(readOnly = true)
	public ZoneResponse get(String zoneId) {
		Zone zone = this.zoneRepository.findById(zoneId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		return toResponse(zone);
	}

	public ZoneResponse create(ZoneCreateRequest request) {
		ZoneRules.check(request);
		try {
			return this.transactionTemplate.execute((status) -> insert(request));
		}
		catch (DataIntegrityViolationException e) {
			// 같은 id를 동시에 만들면 뒤의 요청이 PK 중복으로 실패한다 → 409
			if (this.zoneRepository.existsById(request.zoneId())) {
				throw new ApiException(ErrorCode.ZONE_ALREADY_EXISTS);
			}
			throw e;
		}
	}

	public ZoneResponse update(String zoneId, ZoneUpdateRequest request) {
		ZoneRules.check(request);
		return this.transactionTemplate.execute((status) -> modify(zoneId, request));
	}

	private ZoneResponse insert(ZoneCreateRequest request) {
		Camera camera = this.cameraRepository.findByIdForUpdate(request.cameraId())
			.orElseThrow(() -> ApiException.invalid("camera_id", "없는 카메라예요."));
		if (this.zoneRepository.existsById(request.zoneId())) {
			throw new ApiException(ErrorCode.ZONE_ALREADY_EXISTS);
		}
		Unit unit = resolveUnit(camera, request.type(), request.unitIds(), request.zoneId());

		Zone zone = new Zone(request.zoneId(), camera, request.name().strip(), request.type(),
				ZoneRules.toRect(request.rect()), ZoneRules.toDoorLockPoint(request.doorLockPoint()));
		this.zoneRepository.save(zone);
		if (unit != null) {
			this.zoneUnitRepository.save(new ZoneUnit(zone, unit));
		}
		camera.touchConfig(KstTime.now());
		this.zoneRepository.flush();
		return ZoneResponse.of(zone, (unit != null) ? List.of(UnitRef.from(unit)) : List.of());
	}

	private ZoneResponse modify(String zoneId, ZoneUpdateRequest request) {
		Zone zone = this.zoneRepository.findByIdForUpdate(zoneId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Camera camera = zone.getCamera();
		Unit unit = resolveUnit(camera, request.type(), request.unitIds(), zoneId);

		// 대상 세대는 지우고 새로 넣는다 (화면에서 고른 결과로 통째로 교체, 다른 영역의 매핑은 그대로)
		this.zoneUnitRepository.deleteByZoneId(zoneId);
		zone.update(request.name().strip(), request.type(), ZoneRules.toRect(request.rect()),
				ZoneRules.toDoorLockPoint(request.doorLockPoint()));
		if (unit != null) {
			this.zoneUnitRepository.save(new ZoneUnit(zone, unit));
		}
		camera.touchConfig(KstTime.now());
		this.zoneRepository.flush();
		return ZoneResponse.of(zone, (unit != null) ? List.of(UnitRef.from(unit)) : List.of());
	}

	/**
	 * 세대 전용 영역의 대상 세대를 확인한다. 공용이면 null (ZoneRules가 빈 목록임을 이미 확인).
	 * <ul>
	 * <li>없는 세대, 카메라와 다른 건물의 세대 → 400 (unit_ids)</li>
	 * <li>같은 카메라의 다른 세대 전용 영역이 다른 세대를 가리키면 400 (tables.md 1.1 A1: 카메라 하나는 한 집 앞만)</li>
	 * </ul>
	 */
	private Unit resolveUnit(Camera camera, ZoneType type, List<Long> unitIds, String zoneId) {
		if (type != ZoneType.PRIVATE) {
			return null;
		}
		Long unitId = unitIds.get(0);
		Unit unit = this.unitRepository.findById(unitId)
			.orElseThrow(() -> ApiException.invalid("unit_ids", "없는 세대예요: " + unitId));
		if (!Objects.equals(unit.getBuilding().getId(), camera.getBuilding().getId())) {
			throw ApiException.invalid("unit_ids", "카메라와 같은 건물의 세대만 지정할 수 있어요.");
		}
		List<Long> others = this.zoneUnitRepository.findPrivateUnitIdsOfCamera(camera.getId(), zoneId);
		if (others.stream().anyMatch((id) -> !id.equals(unitId))) {
			throw ApiException.invalid("unit_ids",
					"이 카메라의 다른 세대 전용 영역과 같은 세대여야 해요. 카메라 하나는 한 집 앞만 찍어요.");
		}
		return unit;
	}

	private ZoneResponse toResponse(Zone zone) {
		Map<String, List<UnitRef>> units = this.zoneUnitRepository.findUnitRefsByZoneIds(List.of(zone.getId()));
		return ZoneResponse.of(zone, units.getOrDefault(zone.getId(), List.of()));
	}

}
