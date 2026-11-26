package com.villaguard.event;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.villaguard.camera.Camera;
import com.villaguard.camera.CameraRepository;
import com.villaguard.camera.Zone;
import com.villaguard.camera.ZoneRepository;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.error.ErrorResponse.FieldError;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.dto.WorkerEventAck;
import com.villaguard.event.dto.WorkerEventCreateRequest;
import com.villaguard.event.dto.WorkerEventResponse;
import com.villaguard.event.dto.WorkerEventUpdateRequest;
import com.villaguard.notification.ResidentAlertPolicy;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 워커 이벤트 수신 (BE-4, contracts 3.1·3.2).
 * <p>
 * 트랜잭션은 READ COMMITTED로 둔다. 영역 행 잠금을 기다리는 동안 다른 요청이 커밋한 이벤트·알림을
 * 잠금을 얻은 뒤의 조회에서 볼 수 있어야 하기 때문이다. MySQL 기본값(REPEATABLE READ)이면
 * 트랜잭션의 첫 조회 시점으로 결과가 고정되어 보지 못할 수 있다.
 */
@Service
public class EventIngestService {

	/** 기본 등급이 SUSPECT인 행동 (contracts 4장). CAUTION → SUSPECT 상향 때 action은 이 중 하나여야 한다 */
	static final Set<EventAction> SUSPECT_ACTIONS = Set.of(EventAction.INTRUSION_ATTEMPT, EventAction.DOOR_TAMPERING,
			EventAction.REPEATED_KNOCKING, EventAction.WALL_CLIMBING);

	private final EventRepository eventRepository;

	private final CameraRepository cameraRepository;

	private final ZoneRepository zoneRepository;

	private final ResidentAlertPolicy residentAlertPolicy;

	public EventIngestService(EventRepository eventRepository, CameraRepository cameraRepository,
			ZoneRepository zoneRepository, ResidentAlertPolicy residentAlertPolicy) {
		this.eventRepository = eventRepository;
		this.cameraRepository = cameraRepository;
		this.zoneRepository = zoneRepository;
		this.residentAlertPolicy = residentAlertPolicy;
	}

	/**
	 * 이벤트를 만든다. 같은 event_id가 이미 있으면 저장하지 않고 현재 상태를 돌려준다 (contracts 1.4).
	 * <ol>
	 * <li>영역 행을 잠근다. 같은 영역 요청은 여기서 한 줄로 선다. 없으면 404</li>
	 * <li>같은 event_id가 있으면 재전송으로 보고 그대로 돌려준다</li>
	 * <li>카메라가 없으면 404, 영역이 그 카메라 소속이 아니면 400 ZONE_CAMERA_MISMATCH</li>
	 * <li>저장한다. AI가 정한 level·action은 바꾸지 않는다 (contracts 5장)</li>
	 * <li>알림 작업을 만든다 (ResidentAlertPolicy). 재전송(2번)이면 만들지 않는다</li>
	 * </ol>
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public CreateResult create(WorkerEventCreateRequest request) {
		Zone zone = this.zoneRepository.findByIdForUpdate(request.zoneId())
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "없는 영역입니다: " + request.zoneId()));

		Optional<Event> existing = this.eventRepository.findById(request.eventId());
		if (existing.isPresent()) {
			return new CreateResult(WorkerEventAck.from(existing.get()), false);
		}

		Camera camera = this.cameraRepository.findById(request.cameraId())
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "없는 카메라입니다: " + request.cameraId()));
		if (!zone.getCamera().getId().equals(camera.getId())) {
			throw new ApiException(ErrorCode.ZONE_CAMERA_MISMATCH,
					"%s는 %s의 영역이 아닙니다".formatted(zone.getId(), camera.getId()));
		}

		Event event = new Event(request.eventId(), camera, zone, request.level(), request.action(),
				KstTime.fromApi(request.startedAt()), toDbConfidence(request.confidence()), request.modelVersion(),
				request.debugJson());
		// 동시에 같은 event_id가 들어온 경우 PK 중복을 여기서 바로 드러내려고 즉시 flush (컨트롤러가 잡아 200 처리)
		this.eventRepository.saveAndFlush(event);
		// 알림 대상·정책 판단과 알림 작업 기록을 같은 트랜잭션에서 한 뒤 응답한다 (contracts 5장, Transactional Outbox)
		this.residentAlertPolicy.createFor(event);
		return new CreateResult(WorkerEventAck.from(event), true);
	}

	/**
	 * 이벤트를 종료하거나 confidence를 갱신하거나 등급을 올린다 (contracts 3.2). 입력 형식은 컨트롤러에서 이미 확인했다.
	 * <ol>
	 * <li>이벤트 행을 잠그고 읽는다(트랜잭션의 첫 조회). 없으면 404</li>
	 * <li>규칙을 모두 확인한 뒤 반영한다. 하나라도 어기면 아무것도 바꾸지 않는다
	 * <ul>
	 * <li>ended_at이 started_at보다 앞서면 400</li>
	 * <li>종료된 이벤트에 다른 ended_at이면 409 EVENT_ENDED. 같은 값이면 재시도로 보고 넘어감 (1.4)</li>
	 * <li>level은 {@link #checkLevel}. 규칙은 요청을 받은 때의 상태로 본다. 진행 중인 CAUTION에 상향과 ended_at이
	 * 함께 오면 둘 다 반영한다</li>
	 * </ul>
	 * </li>
	 * <li>상향이면 영역 행을 잠근다. 잠금 순서는 이벤트 → 영역이다. 영역 → 이벤트 순서로 잠그는 곳이 없어 교착이 생기지 않고,
	 * 같은 영역의 이벤트 생성(POST)과 한 줄로 서서 5분 제한이 뚫리지 않는다 (READ COMMITTED, {@link #create} 참고)</li>
	 * <li>OPEN이면 ended_at으로 종료. confidence는 종료 여부와 관계없이 저장된 값보다 클 때만 갱신. 상향이면 등급·행동을 바꾼다</li>
	 * <li>상향이면 SUSPECT 알림 작업을 만든다(ResidentAlertPolicy, POST와 같은 규칙). CAUTION 알림을 받은 주민에게도 다시 보낸다.
	 * 5분 제한은 같은 영역의 SUSPECT 알림 작업과 이 이벤트의 started_at으로 비교한다</li>
	 * </ol>
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public WorkerEventResponse update(String eventId, WorkerEventUpdateRequest request) {
		Event event = this.eventRepository.findByIdForUpdate(eventId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "없는 이벤트입니다: " + eventId));

		LocalDateTime endedAt = KstTime.fromApi(request.endedAt());
		if (endedAt != null) {
			if (endedAt.isBefore(event.getStartedAt())) {
				throw ApiException.invalid(List.of(new FieldError("ended_at", "started_at보다 앞설 수 없습니다")));
			}
			if (event.isEnded() && !endedAt.equals(event.getEndedAt())) {
				throw new ApiException(ErrorCode.EVENT_ENDED);
			}
		}
		boolean upgrade = (request.level() != null) && checkLevel(event, request);

		if (upgrade) {
			this.zoneRepository.findByIdForUpdate(event.getZone().getId())
				.orElseThrow(() -> new IllegalStateException("이벤트의 영역이 없습니다: " + eventId));
		}
		if (endedAt != null && !event.isEnded()) {
			event.end(endedAt);
		}
		if (request.confidence() != null) {
			// 저장된 값보다 클 때만 갱신. 같거나 작으면 200이고 값은 그대로 (순서가 뒤바뀐 재전송 대비)
			event.raiseConfidence(toDbConfidence(request.confidence()));
		}
		if (upgrade) {
			event.upgradeToSuspect(request.action());
			// 상향 알림도 이벤트 갱신과 같은 트랜잭션에서 기록한 뒤 응답한다 (contracts 5장, Transactional Outbox)
			this.residentAlertPolicy.createFor(event);
		}
		return WorkerEventResponse.from(event);
	}

	/**
	 * 요청의 level(항상 SUSPECT, 컨트롤러에서 확인)을 현재 이벤트와 비교한다. 실제 상향이면 true.
	 * <ul>
	 * <li>이미 SUSPECT: action이 없거나 같으면 워커 재시도로 보고 아무것도 바꾸지 않음. 다르면 상향 없는 action 변경이라 400</li>
	 * <li>CAUTION이고 종료됨: 409 EVENT_ENDED. action이 잘못돼도 409가 먼저다</li>
	 * <li>CAUTION이고 진행 중: action이 없거나 SUSPECT 기본 행동(contracts 4장)이 아니면 400. 맞으면 상향</li>
	 * </ul>
	 */
	private boolean checkLevel(Event event, WorkerEventUpdateRequest request) {
		if (event.getLevel() == EventLevel.SUSPECT) {
			if (request.action() != null && request.action() != event.getAction()) {
				throw ApiException.invalid(List.of(new FieldError("action", "등급 상향 없이 action만 바꿀 수 없습니다")));
			}
			return false;
		}
		if (event.isEnded()) {
			throw new ApiException(ErrorCode.EVENT_ENDED);
		}
		if (request.action() == null) {
			throw ApiException.invalid(List.of(new FieldError("action", "등급을 올릴 때는 action도 보내야 합니다")));
		}
		if (!SUSPECT_ACTIONS.contains(request.action())) {
			throw ApiException.invalid(List.of(new FieldError("action", "기본 등급이 SUSPECT인 행동만 보낼 수 있습니다")));
		}
		return true;
	}

	/** 이미 저장된 이벤트의 현재 상태 (PK 중복 뒤 재조회용) */
	@Transactional(readOnly = true)
	public Optional<WorkerEventAck> findAck(String eventId) {
		return this.eventRepository.findById(eventId).map(WorkerEventAck::from);
	}

	/** DB 컬럼 DECIMAL(4,3)에 맞춰 소수 셋째 자리로 반올림 */
	static BigDecimal toDbConfidence(BigDecimal confidence) {
		return confidence.setScale(3, RoundingMode.HALF_UP);
	}

	/** 생성 결과. created가 false면 이미 있던 이벤트 (200) */
	public record CreateResult(WorkerEventAck ack, boolean created) {
	}

}
