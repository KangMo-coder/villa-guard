package com.villaguard.resident;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import com.villaguard.event.FpReport;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.ResidentEventAccess;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UserResponse;
import com.villaguard.event.UserResponseRepository;
import com.villaguard.notification.OperatorAlertService;
import com.villaguard.security.AuthUser;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * U04 응답 저장·U05 오탐 신고 (openapi createResponse·createReport, D-06, D-07, D-08, BE-10).
 * <ul>
 * <li>RESIDENT만, 우리 세대 이벤트만 ({@link ResidentEventAccess}). 운영자·공용 영역·다른 세대는 403</li>
 * <li>응답은 SUSPICIOUS·UNSURE만 이력으로 쌓는다. NORMAL은 신고와 한 트랜잭션으로만 저장한다</li>
 * <li>신고는 이벤트당 1건. 신고가 생기면 그 이벤트의 응답은 잠긴다(이벤트 단위, 다른 세대 신고 포함)</li>
 * </ul>
 * <p>
 * 잠금 순서: 두 API 모두 트랜잭션의 첫 조회로 이벤트 행을 잠근다(SELECT ... FOR UPDATE). BE-4 PATCH·BE-8 판정·확인 처리·
 * BE-9 클립 저장과 같은 순서라 서로 줄을 서고 교착이 생기지 않는다. 격리 수준은 기본값(REPEATABLE READ)이며,
 * 잠금을 잡은 뒤 첫 일반 조회에서 스냅샷이 만들어지므로 앞 요청이 커밋한 신고가 보인다(VerdictService와 같은 근거).
 * 신고 여부 확인은 일반 조회라 fp_report에 gap lock을 잡지 않는다.
 * <p>
 * 그래도 uk_fp_report_event 위반이 나면(이벤트 잠금을 거치지 않은 저장이 생기는 경우 등) 409로 바꾼다. 이 예외는 트랜잭션을
 * 롤백 전용으로 만들기 때문에 트랜잭션이 끝난 바깥(TransactionTemplate 밖)에서 바꾼다. NORMAL 응답도 함께 롤백된다.
 * <p>
 * 응답을 저장한 같은 트랜잭션에서 OperatorAlertService에 알린다. '실제 의심' 응답의 운영자 알림 작업(D-10, 이벤트당 1회)은
 * 이벤트 행을 잠근 채 만들어서 동시에 응답해도 1건이다.
 */
@Service
public class EventResponseService {

	private final EventRepository eventRepository;

	private final UserResponseRepository userResponseRepository;

	private final FpReportRepository fpReportRepository;

	private final UserRepository userRepository;

	private final ResidentEventAccess residentEventAccess;

	private final OperatorAlertService operatorAlertService;

	private final TransactionTemplate transactionTemplate;

	public EventResponseService(EventRepository eventRepository, UserResponseRepository userResponseRepository,
			FpReportRepository fpReportRepository, UserRepository userRepository,
			ResidentEventAccess residentEventAccess, OperatorAlertService operatorAlertService,
			PlatformTransactionManager transactionManager) {
		this.eventRepository = eventRepository;
		this.userResponseRepository = userResponseRepository;
		this.fpReportRepository = fpReportRepository;
		this.userRepository = userRepository;
		this.residentEventAccess = residentEventAccess;
		this.operatorAlertService = operatorAlertService;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	/**
	 * 응답 저장. 신고 전까지 몇 번이든 바꿀 수 있고 바꿀 때마다 행이 하나씩 쌓인다(최신 행이 현재 응답).
	 * 응답이 생기면 확인 완료(D-08).
	 */
	public ResponseResult respond(String eventId, AuthUser resident, ResponseRequest request) {
		requireResident(resident);
		if (request.response() == ResponseType.NORMAL) {
			throw ApiException.invalid("response", "'정상이에요'는 오탐 신고로 제출해 주세요.");
		}
		return this.transactionTemplate.execute((status) -> {
			Event event = lockAccessibleEvent(eventId, resident);
			if (this.fpReportRepository.existsByEvent_Id(eventId)) {
				throw new ApiException(ErrorCode.RESPONSE_LOCKED);
			}
			UserResponse saved = this.userResponseRepository
				.saveAndFlush(new UserResponse(event, userOf(resident), request.response()));
			this.operatorAlertService.onResponseSaved(event, request.response());
			return ResponseResult.of(saved);
		});
	}

	/**
	 * 오탐 신고. NORMAL 응답과 신고를 한 트랜잭션으로 저장한다. 실패하면 아무것도 남지 않고 기존 응답이 유지된다.
	 * 여러 기기에서 동시에 보내도 1건만 저장되고 나머지는 409 REPORT_ALREADY_EXISTS.
	 */
	public ReportResult report(String eventId, AuthUser resident, ReportRequest request) {
		requireResident(resident);
		try {
			return this.transactionTemplate.execute((status) -> saveReport(eventId, resident, request));
		}
		catch (DataIntegrityViolationException e) {
			if (this.fpReportRepository.existsByEvent_Id(eventId)) {
				throw new ApiException(ErrorCode.REPORT_ALREADY_EXISTS);
			}
			throw e;
		}
	}

	private ReportResult saveReport(String eventId, AuthUser resident, ReportRequest request) {
		Event event = lockAccessibleEvent(eventId, resident);
		if (this.fpReportRepository.existsByEvent_Id(eventId)) {
			throw new ApiException(ErrorCode.REPORT_ALREADY_EXISTS);
		}
		UserResponse normal = this.userResponseRepository
			.saveAndFlush(new UserResponse(event, userOf(resident), ResponseType.NORMAL));
		FpReport report = this.fpReportRepository.saveAndFlush(new FpReport(event, normal, request.reason(),
				request.normalizedDetail(), request.trainingConsent()));
		return ReportResult.of(normal, report);
	}

	/** 이벤트 행을 잠그고(첫 조회) 우리 세대 이벤트인지 확인한다. 없으면 404, 아니면 403 */
	private Event lockAccessibleEvent(String eventId, AuthUser resident) {
		Event event = this.eventRepository.findByIdForUpdate(eventId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		this.residentEventAccess.check(resident, event);
		return event;
	}

	private User userOf(AuthUser resident) {
		return this.userRepository.getReferenceById(resident.userId());
	}

	/** 경로 보안(SecurityConfig)이 먼저 막지만 응답·신고는 주민만이라는 규칙을 여기서도 지킨다 */
	private static void requireResident(AuthUser resident) {
		if (resident == null || !resident.isResident() || resident.unitId() == null) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
	}

}
