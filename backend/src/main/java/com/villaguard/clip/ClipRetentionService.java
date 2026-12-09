package com.villaguard.clip;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import com.villaguard.event.FpReportRepository;
import com.villaguard.event.ReportStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * [Should] 클립 30일 삭제 (D-11, BE-19, tables.md 3.8 clip_deleted_at). 주기 작업({@link ClipRetentionJob})이
 * 모드에 따라 부른다. 확인 모드(dry-run)는 {@link #previewExpired()}로 대상만 세고, 실제 삭제(delete)는 {@link #deleteExpired()}.
 * <p>
 * 실제 삭제 순서:
 * <ol>
 * <li>대상 고르기: 업로드 시각(clip_uploaded_at)이 지금 − 보관 기간 이전이고 아직 지우지 않은 클립을 오래된 순으로 최대 batch-size개</li>
 * <li>한 건씩 짧은 트랜잭션: 이벤트 행을 잠그고(FOR UPDATE, 업로드·판정·응답과 같은 방식) 조건을 다시 확인한 뒤
 * 저장소 파일을 지우고 clip_deleted_at을 기록한다. 대상을 고른 뒤 다시 올라온 클립은 업로드 시각이 새로워져 건너뛴다</li>
 * <li>파일을 먼저 지우고 기록한다. 기록이 실패하면 다음 실행에서 다시 대상이 되고, 없는 파일 삭제는 오류가 아니라서 안전하다.
 * 반대로 기록을 먼저 하면 파일 삭제가 실패했을 때 파일이 남은 채 다시는 대상이 되지 않는다(D-11 개인정보, architecture 9장)</li>
 * <li>저장소 오류는 그 건만 롤백하고 다음 건으로 넘어간다. 다음 실행에서 다시 시도한다</li>
 * </ol>
 * 이벤트 행과 clip_key는 남긴다(tables.md 3.3 "행은 남김"). 클립 상태는 EXPIRED가 되어 재생 URL이 나가지 않고 내보내기에서도 빠진다.
 * <p>
 * 한계: 업로드는 파일을 트랜잭션 밖에서 먼저 저장하고 나서 행을 잠근다(ClipUploadService). 그래서 보관 기간이 지난 이벤트에
 * 클립이 다시 올라오는 중에 이 작업이 그 행을 먼저 잠그면, 방금 저장된 새 파일을 지우고 뒤이은 업로드 기록으로 상태가 READY로
 * 돌아갈 수 있다. 워커가 30일 지난 이벤트의 클립을 다시 보내는 경우는 없어서 막지 않는다.
 */
@Service
public class ClipRetentionService {

	private static final Logger log = LoggerFactory.getLogger(ClipRetentionService.class);

	/** 확인 모드 로그에 보여 줄 이벤트 id 개수 */
	static final int PREVIEW_SAMPLE_SIZE = 10;

	private final EventRepository eventRepository;

	private final FpReportRepository fpReportRepository;

	private final ClipStorage storage;

	private final ClipRetentionProperties properties;

	private final Clock clock;

	private final TransactionTemplate transactionTemplate;

	public ClipRetentionService(EventRepository eventRepository, FpReportRepository fpReportRepository,
			ClipStorage storage, ClipRetentionProperties properties, Clock clock,
			PlatformTransactionManager transactionManager) {
		properties.validate();
		this.eventRepository = eventRepository;
		this.fpReportRepository = fpReportRepository;
		this.storage = storage;
		this.properties = properties;
		this.clock = clock;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	/**
	 * 확인 모드: 보관 기간이 지난 클립이 몇 건인지, 그중 아직 판정되지 않은 오탐 신고가 걸린 건수, 오래된 순 앞 10건의
	 * 이벤트 id만 돌려준다. 파일 삭제·clip_deleted_at 기록·행 잠금은 하지 않는다 (12/8 원모님 요청, S3 삭제는 되돌릴 수 없어서 먼저 확인).
	 * 판정 대기 신고 건수는 지워지면 운영자도 클립을 볼 수 없어서(#109 원모님 리뷰) 켜기 전에 먼저 판정하도록 알려 주려는 것
	 */
	public Preview previewExpired() {
		LocalDateTime cutoff = cutoff(now());
		long count = this.eventRepository.countClipRetentionTargets(cutoff);
		if (count == 0) {
			return new Preview(0, 0, cutoff, List.of());
		}
		long pendingReports = this.fpReportRepository.countOnClipRetentionTargets(ReportStatus.PENDING, cutoff);
		List<String> sampleIds = this.eventRepository.findClipRetentionTargetIds(cutoff,
				PageRequest.of(0, PREVIEW_SAMPLE_SIZE));
		return new Preview(count, pendingReports, cutoff, sampleIds);
	}

	/**
	 * 보관 기간이 지난 클립을 최대 batch-size개 지운다.
	 *
	 * @return 지운 건수·건너뛴 건수·실패한 건수
	 */
	public Result deleteExpired() {
		LocalDateTime now = now();
		LocalDateTime cutoff = cutoff(now);
		List<String> ids = this.eventRepository.findClipRetentionTargetIds(cutoff,
				PageRequest.of(0, this.properties.batchSize()));
		int deleted = 0;
		int skipped = 0;
		int failed = 0;
		for (String id : ids) {
			try {
				if (deleteOne(id, cutoff, now)) {
					deleted++;
				}
				else {
					skipped++;
				}
			}
			catch (RuntimeException e) {
				failed++;
				// 로그에는 이벤트 id와 요약만 남긴다. S3 오류 메시지에는 역할 ARN·버킷 이름이 들어갈 수 있음 (#77 리뷰, 업로드와 같은 규칙)
				log.warn("클립 보관 만료 삭제 실패 event_id={} ({})", id, summarize(e));
			}
		}
		return new Result(deleted, skipped, failed);
	}

	/** DB 시각 컬럼이 초 단위라 잘라서 쓴다 (KstTime.now()와 같은 기준) */
	private LocalDateTime now() {
		return LocalDateTime.now(this.clock).truncatedTo(ChronoUnit.SECONDS);
	}

	/** 지금 − 보관 기간. 업로드 시각이 이 시각 이하면 대상 */
	private LocalDateTime cutoff(LocalDateTime now) {
		return now.minus(this.properties.period());
	}

	/** @return 지웠으면 true, 그사이 다시 올라왔거나 이미 지워져 건너뛰었으면 false */
	private boolean deleteOne(String id, LocalDateTime cutoff, LocalDateTime now) {
		Boolean deleted = this.transactionTemplate.execute((status) -> {
			Event event = this.eventRepository.findByIdForUpdate(id).orElse(null);
			if (event == null || !event.isClipRetentionExpired(cutoff)) {
				return false;
			}
			try {
				this.storage.delete(event.getClipKey());
			}
			catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			event.markClipDeleted(now);
			return true;
		});
		return Boolean.TRUE.equals(deleted);
	}

	/** 로그용 요약. 저장소 예외(ClipStorageException)는 이미 요약된 메시지, 나머지는 예외 종류만 (경로·ARN이 섞이지 않게) */
	private static String summarize(RuntimeException e) {
		if (e instanceof ClipStorageException) {
			return e.getMessage();
		}
		if (e instanceof UncheckedIOException io) {
			return io.getCause().getClass().getName();
		}
		return e.getClass().getName();
	}

	/**
	 * 확인 모드 결과.
	 *
	 * @param count 지금 삭제 대상인 클립 건수 (실제 삭제 모드면 한 번에 batch-size개씩 지움)
	 * @param pendingReports 그중 아직 판정되지 않은(PENDING) 오탐 신고가 걸린 건수. 지워지면 운영자도 클립을 볼 수 없음
	 * @param cutoff 이 시각 이하에 업로드한 클립이 대상
	 * @param sampleIds 오래된 순 앞 10건의 이벤트 id
	 */
	public record Preview(long count, long pendingReports, LocalDateTime cutoff, List<String> sampleIds) {

	}

	/**
	 * 한 번 돈 결과.
	 *
	 * @param deleted 파일을 지우고 보관 만료로 기록한 건수
	 * @param skipped 대상을 고른 뒤 다시 올라왔거나 이미 지워져 건너뛴 건수
	 * @param failed 저장소·DB 오류로 실패한 건수 (다음 실행에서 다시 시도)
	 */
	public record Result(int deleted, int skipped, int failed) {

		public int total() {
			return this.deleted + this.skipped + this.failed;
		}

	}

}
