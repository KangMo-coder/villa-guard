package com.villaguard.clip;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import com.villaguard.common.time.KstTime;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 만료되는 재생 URL 발급 (BE-9, contracts 3.3, openapi EventDetail의 clip_url·clip_url_expires_at).
 * 이벤트 상세 API(BE-10)가 응답을 만들 때 부른다. 권한 확인은 상세 API에서 끝낸 뒤 부른다.
 * <ul>
 * <li>로컬: http://localhost:8080/api/clips/{event_id}?expires=...&amp;signature=... ({@link LocalClipStorage})</li>
 * <li>배포: S3 서명 URL ({@link S3ClipStorage})</li>
 * </ul>
 * 재생 중 URL이 만료되면 FE가 상세 API를 다시 불러 새 URL을 받는다(openapi, FE-3 #72).
 */
@Component
public class ClipUrlIssuer {

	private final ClipStorage storage;

	private final Duration ttl;

	private final Clock clock;

	/** clock은 ClockConfig의 Clock 빈 */
	@Autowired
	public ClipUrlIssuer(ClipStorage storage, ClipProperties properties, Clock clock) {
		this(storage, properties.urlTtl(), clock);
	}

	ClipUrlIssuer(ClipStorage storage, Duration ttl, Clock clock) {
		this.storage = storage;
		this.ttl = ttl;
		this.clock = clock;
	}

	/**
	 * 재생 URL. 클립이 READY일 때만 값이 있다 (PREPARING·EXPIRED는 빈 값 → 응답의 clip_url·clip_url_expires_at은 null).
	 * 만료 시각은 초 단위로 맞춘다(응답 시각 형식과 로컬 서명의 expires가 같은 값이 되게).
	 */
	public Optional<ClipUrl> issue(Event event) {
		if (event.getClipStatus() != ClipStatus.READY) {
			return Optional.empty();
		}
		Instant expiresAt = this.clock.instant().truncatedTo(ChronoUnit.SECONDS).plus(this.ttl);
		String url = this.storage.playbackUrl(event.getId(), event.getClipKey(), expiresAt);
		return Optional.of(new ClipUrl(url, KstTime.toApi(LocalDateTime.ofInstant(expiresAt, KstTime.ZONE))));
	}

	/**
	 * @param url &lt;video src&gt;에 넣을 주소 (응답 clip_url)
	 * @param expiresAt 만료 시각 +09:00 (응답 clip_url_expires_at)
	 */
	public record ClipUrl(String url, OffsetDateTime expiresAt) {
	}

}
