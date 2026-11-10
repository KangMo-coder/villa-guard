package com.villaguard.clip;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.error.ErrorResponse.FieldError;

import org.springframework.web.multipart.MultipartFile;

/**
 * 클립 업로드 입력 규칙 (contracts 3.3). 어기면 파일을 저장하기 전에 거절한다.
 * <ul>
 * <li>50MB 초과: 413 PAYLOAD_TOO_LARGE. 보통은 multipart 설정(파일 50MB·요청 55MB)에서 먼저 걸리고, 설정이 바뀌어도
 * 계약을 지키도록 여기서 한 번 더 본다</li>
 * <li>빈 파일, MP4가 아닌 파일, clip_ended_at이 clip_started_at보다 앞섬: 400 INVALID_REQUEST + errors</li>
 * </ul>
 * MP4 확인은 파일 앞부분의 ftyp 상자만 본다(ISO BMFF: 4바이트 크기 + "ftyp"). 코덱(H.264)·해상도·fps는 워커 책임이라 보지 않는다.
 */
final class ClipUploadRules {

	/** 계약의 50MB. multipart 설정(spring.servlet.multipart.max-file-size: 50MB)과 같은 단위(1MB = 1024 × 1024 바이트) */
	static final long MAX_CLIP_BYTES = 50L * 1024 * 1024;

	private static final byte[] FTYP = "ftyp".getBytes(StandardCharsets.US_ASCII);

	private ClipUploadRules() {
	}

	static void validate(MultipartFile file, OffsetDateTime clipStartedAt, OffsetDateTime clipEndedAt) {
		if (file.getSize() > MAX_CLIP_BYTES) {
			throw new ApiException(ErrorCode.PAYLOAD_TOO_LARGE);
		}
		List<FieldError> errors = new ArrayList<>();
		if (file.isEmpty()) {
			errors.add(new FieldError("file", "빈 파일이에요."));
		}
		else if (!isMp4(file)) {
			errors.add(new FieldError("file", "MP4 파일만 올릴 수 있어요."));
		}
		if (clipEndedAt.isBefore(clipStartedAt)) {
			errors.add(new FieldError("clip_ended_at", "clip_started_at보다 앞설 수 없어요."));
		}
		if (!errors.isEmpty()) {
			throw ApiException.invalid(errors);
		}
	}

	/** 앞 8바이트 중 5~8번째가 "ftyp"인지 */
	static boolean isMp4(MultipartFile file) {
		try (InputStream in = file.getInputStream()) {
			byte[] head = in.readNBytes(8);
			return head.length == 8 && Arrays.equals(head, 4, 8, FTYP, 0, 4);
		}
		catch (IOException e) {
			return false;
		}
	}

}
