package com.villaguard.operator;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.villaguard.camera.Camera;
import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.Zone;
import com.villaguard.clip.ClipStorage;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.FpReport;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.OperatorVerdictRepository;
import com.villaguard.event.UserResponse;
import com.villaguard.event.UserResponseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 판정 완료 데이터 내보내기 (BE-10, D-12, openapi exportVerdicts). 화면 없이 운영자가 수동으로 부른다.
 * <p>
 * DB 조회는 여기서 한 트랜잭션으로 끝내고, ZIP 쓰기(클립 읽기)는 트랜잭션 밖에서 {@link ExportZipWriter}가 한다.
 * 클립을 받는 동안 DB 연결을 붙잡지 않기 위해서다.
 */
@Service
public class ExportService {

	private final OperatorVerdictRepository verdictRepository;

	private final UserResponseRepository userResponseRepository;

	private final FpReportRepository fpReportRepository;

	public ExportService(OperatorVerdictRepository verdictRepository, UserResponseRepository userResponseRepository,
			FpReportRepository fpReportRepository) {
		this.verdictRepository = verdictRepository;
		this.userResponseRepository = userResponseRepository;
		this.fpReportRepository = fpReportRepository;
	}

	/**
	 * 판정 시각이 from 이상 to 미만인 이벤트. from이 to보다 늦거나 같으면 400(errors[].field = to).
	 */
	@Transactional(readOnly = true)
	public ExportData collect(OffsetDateTime from, OffsetDateTime to) {
		if (!from.isBefore(to)) {
			throw ApiException.invalid("to", "from보다 뒤여야 해요.");
		}
		LocalDateTime fromKst = KstTime.fromApi(from);
		LocalDateTime toKst = KstTime.fromApi(to);
		List<OperatorVerdict> verdicts = this.verdictRepository.findForExport(fromKst, toKst);
		if (verdicts.isEmpty()) {
			return new ExportData(List.of(), Map.of());
		}
		List<String> eventIds = verdicts.stream().map((v) -> v.getEvent().getId()).toList();
		Map<String, UserResponse> responses = this.userResponseRepository.findCurrentByEventIdIn(eventIds)
			.stream()
			.collect(Collectors.toMap((r) -> r.getEvent().getId(), Function.identity()));
		Map<String, FpReport> reports = this.fpReportRepository.findByEvent_IdIn(eventIds)
			.stream()
			.collect(Collectors.toMap((r) -> r.getEvent().getId(), Function.identity()));

		List<ExportRecord> records = new ArrayList<>(verdicts.size());
		Map<String, String> clipKeys = new LinkedHashMap<>();
		for (OperatorVerdict verdict : verdicts) {
			Event event = verdict.getEvent();
			FpReport report = reports.get(event.getId());
			UserResponse response = responses.get(event.getId());
			// 학습 활용 동의는 클립과 신고 내용(사유·설명) 모두에 적용 (D-11, U05 안내 "영상과 신고 내용")
			boolean consent = (report != null) && report.isTrainingConsent();
			// 클립은 학습 동의했고 재생 가능한(업로드됨, 30일 삭제 전) 것만 (D-11)
			boolean includeClip = consent && event.getClipStatus() == ClipStatus.READY;
			if (includeClip) {
				clipKeys.put(event.getId(), event.getClipKey());
			}
			records.add(toRecord(event, verdict, report, response, consent, includeClip));
		}
		return new ExportData(List.copyOf(records), Map.copyOf(clipKeys));
	}

	private static ExportRecord toRecord(Event event, OperatorVerdict verdict, FpReport report, UserResponse response,
			boolean consent, boolean includeClip) {
		Zone zone = event.getZone();
		Camera camera = event.getCamera();
		return new ExportRecord(event.getId(), camera.getId(), zone.getId(), event.getLevel(), event.getAction(),
				KstTime.toApi(event.getStartedAt()), KstTime.toApi(event.getEndedAt()), event.getConfidence(),
				event.getModelVersion(), includeClip ? ExportZipWriter.clipEntry(event.getId()) : null,
				includeClip ? KstTime.toApi(event.getClipStartedAt()) : null,
				includeClip ? KstTime.toApi(event.getClipEndedAt()) : null, zone.getType(),
				RectDto.from(zone.getRect()), PointDto.from(zone.getDoorLockPoint()), camera.getWidth(),
				camera.getHeight(), (response != null) ? response.getResponse() : null,
				consent ? report.getReason() : null, consent ? report.getDetail() : null, consent,
				verdict.getVerdict(), verdict.getNote(), KstTime.toApi(verdict.getCreatedAt()));
	}

	/**
	 * 내보낼 행과 ZIP에 넣을 클립.
	 *
	 * @param clipKeys event_id → 저장소 키. 행의 clip_file이 있는 이벤트만
	 */
	public record ExportData(List<ExportRecord> records, Map<String, String> clipKeys) {

		/** 저장소 키. {@link ClipStorage#clipKey}와 같지만 DB 값을 그대로 쓴다 */
		public String clipKey(String eventId) {
			return this.clipKeys.get(eventId);
		}

	}

}
