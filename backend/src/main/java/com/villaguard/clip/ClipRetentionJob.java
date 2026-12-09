package com.villaguard.clip;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * [Should] 클립 30일 삭제 주기 작업 (D-11, BE-19). 1시간마다 {@link ClipRetentionService#deleteExpired()}를 부른다.
 * <ul>
 * <li>하루 한 번이면 최대 31일까지 남을 수 있어 1시간으로 둔다. 대상은 인덱스(idx_event_clip_retention)로 찾아서 가볍다</li>
 * <li>기동 직후에는 5분 기다린다. 배포 직후 확인하는 동안 바로 지우지 않게</li>
 * <li>app.clip.retention.enabled(환경 변수 CLIP_RETENTION_ENABLED)가 false면 만들지 않는다. 기본은 켜짐.
 * 테스트는 application-test.yml에서 끈다(DB 테스트는 서비스를 직접 부름)</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "app.clip.retention.enabled", havingValue = "true", matchIfMissing = true)
public class ClipRetentionJob {

	private static final Logger log = LoggerFactory.getLogger(ClipRetentionJob.class);

	private final ClipRetentionService service;

	public ClipRetentionJob(ClipRetentionService service) {
		this.service = service;
	}

	@Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
	public void run() {
		try {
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
