package com.villaguard.common.time;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.TimeZone;

/**
 * 한국 시간(KST) 기준 시각 규칙 (contracts 1.2, api-conventions 4장, tables.md 1장).
 * <ul>
 * <li>DB·엔티티: {@link LocalDateTime}, 한국 시간 그대로, 초 단위 (DATETIME)</li>
 * <li>API 요청·응답 DTO: {@link OffsetDateTime}. 응답은 {@link #toApi}로 바꿔 {@code 2026-11-02T22:14:05+09:00}
 * 형태로 내보내고, 요청은 {@link #fromApi}로 KST {@code LocalDateTime}으로 바꿔 저장한다</li>
 * <li>DTO에 {@code LocalDateTime}을 그대로 두면 Jackson이 {@code +09:00} 없이 내보내므로 쓰지 않는다</li>
 * </ul>
 * JVM 기본 시간대도 Asia/Seoul로 고정한다({@link #useAsJvmDefault}). 배포 이미지(eclipse-temurin)는 기본이 UTC라서,
 * 고정하지 않으면 {@code LocalDateTime.now()}가 UTC 벽시계가 되어 DB 기본값(KST)과 9시간 어긋난다.
 */
public final class KstTime {

	public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	private KstTime() {
	}

	/** JVM 기본 시간대를 Asia/Seoul로 고정한다. 앱 기동 전(main)과 DB 테스트 준비에서 부른다 */
	public static void useAsJvmDefault() {
		TimeZone.setDefault(TimeZone.getTimeZone(ZONE));
	}

	/** 현재 한국 시간, 초 단위 */
	public static LocalDateTime now() {
		return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.SECONDS);
	}

	/** DB 시각(KST) → API 응답 시각(+09:00, 초 단위). null은 null */
	public static OffsetDateTime toApi(LocalDateTime kst) {
		if (kst == null) {
			return null;
		}
		return kst.truncatedTo(ChronoUnit.SECONDS).atZone(ZONE).toOffsetDateTime();
	}

	/**
	 * API 요청 시각 → DB 시각(KST, 초 단위). 다른 오프셋(예: Z)으로 와도 같은 순간의 한국 시간으로 바꾼다. null은 null
	 */
	public static LocalDateTime fromApi(OffsetDateTime value) {
		if (value == null) {
			return null;
		}
		return value.atZoneSameInstant(ZONE).toLocalDateTime().truncatedTo(ChronoUnit.SECONDS);
	}

}
