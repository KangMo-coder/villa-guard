package com.villaguard.operator;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A06 감시영역 조회·생성·수정 (D-04, D-16, tables.md 1.2·3.7).
 * <ul>
 * <li>입력 규칙은 {@link ZoneRules}, 여기서는 DB를 봐야 하는 규칙(카메라·세대 존재, 같은 건물)을 본다</li>
 * <li>세대 전용 영역은 대상 세대를 여러 개 가질 수 있다(다중 선택, zone_unit N:M)</li>
 * <li>저장하면 camera.config_updated_at을 올려 워커가 다음 조회(5분마다)에서 영역을 교체하게 한다(contracts 3.4)</li>
 * <li><b>삭제 API는 없다.</b> event.zone_id가 zone을 참조하는 FK(fk_event_zone)라 이벤트가 생긴 영역은 지울 수 없다
 * (api-conventions 9장)</li>
 * </ul>
 * <p>
 * 생성·수정 트랜잭션은 READ COMMITTED다 (#70 리뷰).
 * REPEATABLE READ에서는 수정의 {@code DELETE FROM zone_unit}이 빈 구간 잠금(gap lock)을 남기고 camera 행을 기다리는데,
 * 같은 카메라의 생성은 camera 행을 먼저 잡은 뒤 그 구간에 zone_unit을 INSERT하려고 해서 서로 기다리는 교착이 났다.
 * READ COMMITTED는 빈 구간 잠금을 걸지 않아 이 교착이 생기지 않는다. 잠그는 순서는 그대로다(BE-21에서 수정이 camera를 잡는 시점만 앞당김).
 * <ul>
 * <li>수정: zone 행 FOR UPDATE → camera 행 FOR UPDATE → zone_unit 교체 → zone·camera UPDATE. BE-4 이벤트 수신(zone 행 FOR UPDATE)과
 * 같이 zone을 먼저 잡는다. camera는 원래 flush 때 UPDATE로 잡던 것을 앞당겨 최신 값으로 읽는다(BE-21)</li>
 * <li>생성: camera 행 FOR UPDATE → zone·zone_unit INSERT → camera UPDATE</li>
 * </ul>
 */
@Service
public class ZoneService {

	private static final Sort CAMERA_THEN_ID = Sort.by(Sort.Order.asc("camera.id"), Sort.Order.asc("id"));

	private final ZoneRepository zoneRepository;

	private final ZoneUnitRepository zoneUnitRepository;

	private final CameraRepository cameraRepository;

	private final UnitRepository unitRepository;

	/** 생성·수정용. READ COMMITTED (클래스 설명) */
	private final TransactionTemplate writeTransaction;

	public ZoneService(ZoneRepository zoneRepository, ZoneUnitRepository zoneUnitRepository,
			CameraRepository cameraRepository, UnitRepository unitRepository,
			PlatformTransactionManager transactionManager) {
		this.zoneRepository = zoneRepository;
		this.zoneUnitRepository = zoneUnitRepository;
		this.cameraRepository = cameraRepository;
		this.unitRepository = unitRepository;
		this.writeTransaction = new TransactionTemplate(transactionManager);
		this.writeTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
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
		Map<String, List<UnitRef>> units = this.zoneUnitRepository.findUnitRefsByZoneIds(List.of(zone.getId()));
		return ZoneResponse.of(zone, units.getOrDefault(zone.getId(), List.of()));
	}

	public ZoneResponse create(ZoneCreateRequest request) {
		ZoneRules.check(request);
		try {
			return this.writeTransaction.execute((status) -> insert(request));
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
		return this.writeTransaction.execute((status) -> modify(zoneId, request));
	}

	private ZoneResponse insert(ZoneCreateRequest request) {
		Camera camera = this.cameraRepository.findByIdForUpdate(request.cameraId())
			.orElseThrow(() -> ApiException.invalid("camera_id", "없는 카메라예요."));
		if (this.zoneRepository.existsById(request.zoneId())) {
			throw new ApiException(ErrorCode.ZONE_ALREADY_EXISTS);
		}
		List<Unit> units = resolveUnits(camera, request.type(), request.unitIds());

		Zone zone = new Zone(request.zoneId(), camera, request.name().strip(), request.type(),
				ZoneRules.toRect(request.rect()), ZoneRules.toDoorLockPoint(request.doorLockPoint()));
		this.zoneRepository.save(zone);
		units.forEach((unit) -> this.zoneUnitRepository.save(new ZoneUnit(zone, unit)));
		camera.touchConfig(KstTime.now());
		this.zoneRepository.flush();
		return ZoneResponse.of(zone, units.stream().map(UnitRef::from).toList());
	}

	private ZoneResponse modify(String zoneId, ZoneUpdateRequest request) {
		Zone zone = this.zoneRepository.findByIdForUpdate(zoneId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		// 카메라 행도 잠그고 최신 값으로 읽는다 (BE-21, #107·#112 리뷰). 잠금 없이 읽으면 같은 카메라의 다른 영역 수정과 같은
		// config_updated_at을 읽어 같은 초로 저장할 수 있어서(워커가 두 번째 변경을 놓침) 생성처럼 FOR UPDATE로 읽는다.
		// 순서는 zone → camera로 원래 flush 때 camera를 UPDATE하던 순서와 같다. zone.getCamera()는 아직 불러오지 않은 프록시라
		// getId()로 id만 꺼내고, 실제 행은 잠금 조회로 처음 읽는다
		Camera camera = this.cameraRepository.findByIdForUpdate(zone.getCamera().getId())
			.orElseThrow(() -> new IllegalStateException("영역의 카메라가 없습니다: " + zoneId));
		List<Unit> units = resolveUnits(camera, request.type(), request.unitIds());

		// 대상 세대는 지우고 새로 넣는다 (화면에서 고른 결과로 통째로 교체, 다른 영역의 매핑은 그대로)
		this.zoneUnitRepository.deleteByZoneId(zoneId);
		zone.update(request.name().strip(), request.type(), ZoneRules.toRect(request.rect()),
				ZoneRules.toDoorLockPoint(request.doorLockPoint()));
		units.forEach((unit) -> this.zoneUnitRepository.save(new ZoneUnit(zone, unit)));
		camera.touchConfig(KstTime.now());
		this.zoneRepository.flush();
		return ZoneResponse.of(zone, units.stream().map(UnitRef::from).toList());
	}

	/**
	 * 세대 전용 영역의 대상 세대를 불러온다(id 순). 공용이면 빈 목록 (ZoneRules가 비어 있음을 이미 확인).
	 * 없는 세대, 카메라와 다른 건물의 세대 → 400 (unit_ids)
	 */
	private List<Unit> resolveUnits(Camera camera, ZoneType type, List<Long> unitIds) {
		if (type != ZoneType.PRIVATE) {
			return List.of();
		}
		List<Unit> units = this.unitRepository.findAllById(unitIds)
			.stream()
			.sorted(Comparator.comparing(Unit::getId))
			.toList();
		if (units.size() != unitIds.size()) {
			Set<Long> missing = new HashSet<>(unitIds);
			units.forEach((u) -> missing.remove(u.getId()));
			throw ApiException.invalid("unit_ids", "없는 세대예요: " + missing.stream().sorted().toList());
		}
		Long buildingId = camera.getBuilding().getId();
		if (units.stream().anyMatch((u) -> !Objects.equals(u.getBuilding().getId(), buildingId))) {
			throw ApiException.invalid("unit_ids", "카메라와 같은 건물의 세대만 지정할 수 있어요.");
		}
		return units;
	}

}
