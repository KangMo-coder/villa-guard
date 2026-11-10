package com.villaguard.clip;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 테스트용 가짜 MP4 내용. 실제 영상이 아니라 앞부분만 MP4(ISO BMFF ftyp 상자) 모양이다.
 * 백엔드는 ftyp만 확인하고 코덱은 보지 않으므로(ClipUploadRules) 이것으로 충분하다.
 */
final class ClipTestFiles {

	private ClipTestFiles() {
	}

	/** ftyp 상자(24바이트) 뒤에 fill 값으로 채운 size바이트 */
	static byte[] mp4(int size, byte fill) {
		byte[] head = new byte[] { 0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0, 'i', 's', 'o', 'm',
				'a', 'v', 'c', '1' };
		byte[] data = new byte[Math.max(size, head.length)];
		Arrays.fill(data, fill);
		System.arraycopy(head, 0, data, 0, head.length);
		return data;
	}

	static byte[] mp4(int size) {
		return mp4(size, (byte) 7);
	}

	/** MP4가 아닌 내용 (JPEG 시작 바이트) */
	static byte[] notMp4() {
		byte[] data = "ÿØÿà not an mp4 file".getBytes(StandardCharsets.ISO_8859_1);
		return data;
	}

}
