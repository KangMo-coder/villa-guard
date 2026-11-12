package com.villaguard.clip;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Optional;

import org.springframework.core.io.InputStreamSource;

/**
 * 클립 파일 저장소 (BE-9, D-14). 개발은 {@link LocalClipStorage}, 배포는 {@link S3ClipStorage}.
 * <p>
 * 키는 저장소 안의 경로이며 DB의 event.clip_key에 저장한다(예: clips/&lt;event_id&gt;.mp4, {@link #clipKey}).
 * 키는 API 응답에 내보내지 않고, 주민·운영자에게는 {@link #playbackUrl}로 만든 만료 URL만 준다 (contracts 3.3).
 */
public interface ClipStorage {

	/** 클립 키. 이벤트마다 하나라서 다시 올리면 같은 키에 덮어쓴다 */
	static String clipKey(String eventId) {
		return "clips/" + eventId + ".mp4";
	}

	/**
	 * 파일을 저장한다. 같은 키가 있으면 덮어쓴다. 저장이 끝나기 전에는 이전 파일이 그대로 보여야 한다
	 * (재생 중인 사람이 반쯤 쓴 파일을 받지 않게).
	 *
	 * @param content 파일 내용. getInputStream()을 부를 때마다 처음부터 읽는 새 스트림을 준다
	 *        (업로드 파일 MultipartFile이 이 형태라 S3 전송을 재시도할 때 다시 읽을 수 있음)
	 * @param size 바이트 수
	 */
	void store(String key, InputStreamSource content, long size) throws IOException;

	/**
	 * 저장된 파일을 읽는다 (BE-10 내보내기 ZIP에 클립을 넣을 때 씀). 받은 스트림은 호출한 쪽이 닫는다.
	 *
	 * @return 파일 내용. 키에 파일이 없으면 빈 값
	 */
	Optional<InputStream> read(String key) throws IOException;

	/** 파일을 지운다. 없으면 아무것도 하지 않는다 ([Should] 30일 삭제에서 씀, D-11) */
	void delete(String key) throws IOException;

	/**
	 * 재생 URL을 만든다. &lt;video src&gt;에 그대로 넣을 수 있는 주소다.
	 *
	 * @param eventId 이벤트 id (로컬 재생 API 경로에 씀)
	 * @param expiresAt 만료 시각 (초 단위)
	 */
	String playbackUrl(String eventId, String key, Instant expiresAt);

}
