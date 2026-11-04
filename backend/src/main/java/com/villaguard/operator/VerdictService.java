package com.villaguard.operator;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import com.villaguard.event.FpReport;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.OperatorVerdictRepository;
import com.villaguard.security.AuthUser;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영자 판정 저장 (openapi createVerdict, D-06, tables.md 1.2).
 * <ul>
 * <li>이벤트당 1회, 저장 후 잠김(재판정 없음). 다시 보내면 409 VERDICT_ALREADY_EXISTS</li>
 * <li>신고가 있는 이벤트면 판정 저장과 fp_report.status = REVIEWED를 한 트랜잭션으로</li>
 * <li>A08 신고 건과 A07 일반 이벤트(신고 없음)가 같은 API를 쓴다</li>
 * </ul>
 * <p>
 * 동시 요청(운영자가 두 번 누르거나 두 탭에서 저장)은 이벤트 행 잠금(SELECT ... FOR UPDATE)으로 줄을 세운다.
 * 뒤에 온 요청은 앞 요청이 커밋된 뒤 판정이 있는 것을 보고 409가 된다.
 * 그래도 uk_operator_verdict_event 위반이 나면 409로 바꾼다. 이 예외는 트랜잭션을 롤백 전용으로 만들기 때문에
 * 트랜잭션 안에서 잡지 않고, 트랜잭션이 끝난 바깥(TransactionTemplate 밖)에서 바꾼다.
 * 격리 수준은 기본값(REPEATABLE READ)을 쓴다. 잠금을 잡은 뒤 첫 일반 조회에서 스냅샷이 만들어지므로
 * 앞 요청이 커밋한 판정이 보인다.
 */
@Service
public class VerdictService {

	private final EventRepository eventRepository;

	private final OperatorVerdictRepository verdictRepository;

	private final FpReportRepository fpReportRepository;

	private final UserRepository userRepository;

	private final TransactionTemplate transactionTemplate;

	public VerdictService(EventRepository eventRepository, OperatorVerdictRepository verdictRepository,
			FpReportRepository fpReportRepository, UserRepository userRepository,
			PlatformTransactionManager transactionManager) {
		this.eventRepository = eventRepository;
		this.verdictRepository = verdictRepository;
		this.fpReportRepository = fpReportRepository;
		this.userRepository = userRepository;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public VerdictResult create(String eventId, AuthUser operator, VerdictRequest request) {
		// 경로 보안(/api/operator/**)이 먼저 막지만, 판정자는 OPERATOR만이라는 규칙(tables.md 1.2)을 여기서도 지킨다
		if (operator == null || !operator.isOperator()) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
		try {
			return this.transactionTemplate.execute((status) -> save(eventId, operator, request));
		}
		catch (DataIntegrityViolationException e) {
			if (this.verdictRepository.existsByEvent_Id(eventId)) {
				throw new ApiException(ErrorCode.VERDICT_ALREADY_EXISTS);
			}
			throw e;
		}
	}

	private VerdictResult save(String eventId, AuthUser operator, VerdictRequest request) {
		Event event = this.eventRepository.findByIdForUpdate(eventId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (this.verdictRepository.existsByEvent_Id(eventId)) {
			throw new ApiException(ErrorCode.VERDICT_ALREADY_EXISTS);
		}
		User operatorUser = this.userRepository.getReferenceById(operator.userId());
		// 앞뒤 공백만 정리해서 저장 (내용은 그대로, 내보내기 decision_basis)
		OperatorVerdict verdict = this.verdictRepository
			.saveAndFlush(new OperatorVerdict(event, operatorUser, request.verdict(), request.note().strip()));

		FpReport report = this.fpReportRepository.findByEvent_Id(eventId).orElse(null);
		if (report != null) {
			report.markReviewed();
		}
		return VerdictResult.of(verdict, (report != null) ? report.getStatus() : null);
	}

}
