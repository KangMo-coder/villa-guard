package com.villaguard.clip;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 워커 클립 업로드 저장 (BE-9, contracts 3.3).
 * <ol>
 * <li>이벤트가 있는지 먼저 본다. 없으면 404이고 파일을 저장하지 않는다</li>
 * <li>파일 저장은 트랜잭션 밖에서 한다. 50MB까지 걸릴 수 있는 작업 동안 이벤트 행을 잠그지 않기 위해서다</li>
 * <li>DB 갱신만 짧은 트랜잭션으로 한다. 첫 조회로 이벤트 행을 잠근다(FOR UPDATE).
 * BE-4 PATCH·BE-8 판정·확인 처리·BE-10 응답과 같은 방식이라 같은 이벤트의 다른 갱신과 한 줄로 처리된다.
 * PK 한 행만 잠그므로 gap lock은 없다</li>
 * </ol>
 * 같은 이벤트에 다시 올리면 같은 키에 덮어쓴다(재시도 안전). 동시에 두 번 올라오면 파일과 DB 값이 서로 다른 요청의 것이 될 수 있지만,
 * 워커는 이벤트마다 같은 클립을 다시 보내는 것이라(재시도) 내용이 같아 문제 되지 않는다.
 * 이벤트 상태(OPEN·ENDED)와 관계없이 받는다.
 */
@Service
public class ClipUploadService {

	private final EventRepository eventRepository;

	private final ClipStorage storage;

	private final TransactionTemplate transactionTemplate;

	public ClipUploadService(EventRepository eventRepository, ClipStorage storage,
			PlatformTransactionManager transactionManager) {
		this.eventRepository = eventRepository;
		this.storage = storage;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	/**
	 * 클립을 저장하고 이벤트에 기록한다. 입력 검증(빈 파일·MP4·크기·시각 순서)은 컨트롤러에서 끝난 상태로 온다.
	 *
	 * @param clipStartedAt started_at − 5초 (KST)
	 * @param clipEndedAt ended_at + 5초 (KST)
	 */
	public void upload(String eventId, MultipartFile file, LocalDateTime clipStartedAt, LocalDateTime clipEndedAt) {
		if (!this.eventRepository.existsById(eventId)) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		String key = ClipStorage.clipKey(eventId);
		long size = file.getSize();
		try {
			this.storage.store(key, file, size);
		}
		catch (IOException e) {
			throw new UncheckedIOException("클립 저장 실패: " + eventId, e);
		}
		this.transactionTemplate.executeWithoutResult((status) -> {
			Event event = this.eventRepository.findByIdForUpdate(eventId)
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
			// size는 컨트롤러에서 50MB 이하로 확인했으므로 INT에 들어간다
			event.attachClip(key, clipStartedAt, clipEndedAt, Math.toIntExact(size), KstTime.now());
		});
	}

}
