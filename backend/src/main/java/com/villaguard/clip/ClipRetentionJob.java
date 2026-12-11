package com.villaguard.clip;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * [Should] 클립 30일 삭제 주기 작업 (D-11, BE-19). 1시간마다 모드(app.clip.retention.mode, 환경 변수 CLIP_RETENTION_MODE)에 따라 돈다.
 * <ul>
 * <li>off(기본): 아무것도 하지 않는다. S3에서 지운 클립은 되돌릴 수 없어서 기본은 꺼 둔다 (12/8 원모님 요청)</li>
 * <li>dry-run: 삭제 대상 건수, 그중 판정 대기 신고가 걸린 건수, 앞 10건의 이벤트 id만 로그로 남긴다({@link ClipRetentionService#previewExpired()}).
 * 지우지 않음. 배포에서는 하루 정도 이 로그를 보고 판정 대기 신고를 먼저 처리한 뒤 delete로 바꾼다(#109 원모님 리뷰)</li>
 * <li>delete: 실제로 지운다({@link ClipRetentionService#deleteExpired()})</li>
 * <li>하루 한 번이면 최대 31일까지 남을 수 있어 1시간으로 둔다. 대상은 인덱스(idx_event_clip_retention)로 찾아서 가볍다</li>
 * <li>기동 직후에는 5분 기다린다. 배포 직후 확인하는 동안 바로 돌지 않게</li>
 * </ul>
 * 테스트는 서비스를 직접 부른다(application-test.yml은 off).
 */
@Component
public class ClipRetentionJob {

	private static final Logger log = LoggerFactory.getLogger(ClipRetentionJob.class);

	private final ClipRetentionService service;

	private final ClipRetentionProperties.Mode mode;

	public ClipRetentionJob(ClipRetentionService service, ClipRetentionProperties properties) {
		this.service = service;
		this.mode = properties.mode();
		// 배포 뒤 어떤 모드로 떴는지 로그로 바로 확인할 수 있게
		log.info("클립 보관 만료 정리 모드: {} (보관 기간 {})", this.mode, properties.period());
	}

	@Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
	public void run() {
		if (this.mode == ClipRetentionProperties.Mode.OFF) {
			return;
		}
		try {
			if (this.mode == ClipRetentionProperties.Mode.DRY_RUN) {
				ClipRetentionService.Preview preview = this.service.previewExpired();
				// 확인 모드는 0건이어도 남긴다. 작업이 돌고 있는지 보려고 켜는 모드라서
				log.info("[확인 모드] 클립 보관 만료 대상 {}건 ({} 이전 업로드, 판정 대기 신고 {}건), 앞 {}건 event_id={} — 지우지 않음",
						preview.count(), preview.cutoff(), preview.pendingReports(), preview.sampleIds().size(),
						preview.sampleIds());
				return;
			}
			ClipRetentionService.Result result = this.service.deleteExpired();
			if (result.total() > 0) {
				log.info("클립 보관 만료 정리: 삭제 {}건, 건너뜀 {}건, 실패 {}건", result.deleted(), result.skipped(),
						result.failed());
			}
		}
		catch (RuntimeException e) {
			// 대상 조회(DB) 오류 등. 다음 실행에서 다시 시도한다. 메시지에 접속 정보가 섞일 수 있어 예외 종류만 남긴다
			log.error("클립 보관 만료 정리 작업 오류 ({})", e.getClass().getName());
		}
	}

}
