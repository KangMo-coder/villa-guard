package com.villaguard.clip;

import java.time.Clock;
import java.time.Instant;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로컬 개발용 클립 재생 (GET /api/clips/{event_id}, openapi streamClip).
 * 배포(S3)에서는 clip_url이 S3 서명 URL이라 이 API를 쓰지 않으므로 404로 답한다.
 */
@Service
public class ClipPlaybackService {

	private final ClipStorage storage;

	private final EventRepository eventRepository;

	private final Clock clock;

	@Autowired
	public ClipPlaybackService(ClipStorage storage, EventRepository eventRepository) {
		this(storage, eventRepository, Clock.systemUTC());
	}

	ClipPlaybackService(ClipStorage storage, EventRepository eventRepository, Clock clock) {
		this.storage = storage;
		this.eventRepository = eventRepository;
		this.clock = clock;
	}

	/**
	 * 서명을 확인하고 클립 파일을 연다.
	 * <ul>
	 * <li>서명 불일치·만료: 401 UNAUTHORIZED (FE는 상세 API를 다시 불러 새 URL을 받음)</li>
	 * <li>이벤트가 없거나 클립이 READY가 아니거나 파일이 없음: 404 NOT_FOUND</li>
	 * </ul>
	 * 서명을 먼저 본다. 서명 없이 이벤트가 있는지 알아낼 수 없게 하기 위해서다.
	 */
	@Transactional(readOnly = true)
	public Resource open(String eventId, long expires, String signature) {
		if (!(this.storage instanceof LocalClipStorage local)) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		Instant now = this.clock.instant();
		if (!local.verify(eventId, expires, signature, now)) {
			throw new ApiException(ErrorCode.UNAUTHORIZED, "재생 주소가 만료됐거나 올바르지 않아요. 이벤트를 다시 열어 주세요.");
		}
		Event event = this.eventRepository.findById(eventId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (event.getClipStatus() != ClipStatus.READY) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		return local.open(event.getClipKey()).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

}
