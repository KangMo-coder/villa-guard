package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 로컬 클립 저장소: 덮어쓰기·삭제, 재생 URL 서명 (BE-9).
 */
class LocalClipStorageTest {

	private static final String SECRET = "test-only-clip-url-secret-0123456789abcdef";

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final String KEY = ClipStorage.clipKey(EVENT_ID);

	@TempDir
	Path dir;

	private LocalClipStorage storage;

	@BeforeEach
	void setUp() {
		this.storage = new LocalClipStorage(this.dir, SECRET, "http://localhost:8080/");
	}

	private static byte[] read(Resource resource) throws IOException {
		return resource.getContentAsByteArray();
	}

	@Test
	@DisplayName("키는 clips/<event_id>.mp4")
	void key() {
		assertThat(KEY).isEqualTo("clips/" + EVENT_ID + ".mp4");
	}

	@Test
	@DisplayName("저장하면 키 경로에 파일이 생기고, 다시 저장하면 덮어쓴다. 임시 파일은 남지 않는다")
	void storeAndOverwrite() throws IOException {
		byte[] first = ClipTestFiles.mp4(300, (byte) 1);
		byte[] second = ClipTestFiles.mp4(120, (byte) 2);

		this.storage.store(KEY, new ByteArrayResource(first), first.length);
		assertThat(read(this.storage.open(KEY).orElseThrow())).isEqualTo(first);
		assertThat(this.dir.resolve(KEY)).exists();

		this.storage.store(KEY, new ByteArrayResource(second), second.length);
		assertThat(read(this.storage.open(KEY).orElseThrow())).isEqualTo(second);

		try (Stream<Path> files = Files.list(this.dir.resolve("clips"))) {
			assertThat(files).containsExactly(this.dir.resolve(KEY));
		}
	}

	@Test
	@DisplayName("삭제하면 열 수 없고, 없는 키를 지워도 오류가 아니다")
	void delete() throws IOException {
		byte[] data = ClipTestFiles.mp4(50);
		this.storage.store(KEY, new ByteArrayResource(data), data.length);

		this.storage.delete(KEY);
		assertThat(this.storage.open(KEY)).isEmpty();
		this.storage.delete(KEY);
	}

	@Test
	@DisplayName("저장 폴더 밖을 가리키는 키는 거절한다")
	void rejectsKeyOutsideRoot() {
		assertThatThrownBy(() -> this.storage.open("../outside.mp4")).isInstanceOf(UncheckedIOException.class);
		assertThatThrownBy(() -> this.storage.store("clips/../../x.mp4", new ByteArrayResource(new byte[1]), 1))
			.isInstanceOf(UncheckedIOException.class);
	}

	@Test
	@DisplayName("재생 URL: {base}/api/clips/{event_id}?expires=<Unix 초>&signature=<서명>, 끝의 / 는 한 번만")
	void playbackUrl() {
		Instant expiresAt = Instant.ofEpochSecond(1793582400L);
		String url = this.storage.playbackUrl(EVENT_ID, KEY, expiresAt);
		UriComponents uri = UriComponentsBuilder.fromUriString(url).build();

		assertThat(url).startsWith("http://localhost:8080/api/clips/" + EVENT_ID + "?expires=1793582400&signature=");
		// 저장 경로(clip_key)는 URL에 넣지 않는다 (api-conventions 4장)
		assertThat(url).doesNotContain("clips/" + EVENT_ID + ".mp4");
		String signature = uri.getQueryParams().getFirst("signature");
		assertThat(signature).matches("[A-Za-z0-9_-]{43}");
		assertThat(this.storage.verify(EVENT_ID, 1793582400L, signature, expiresAt.minusSeconds(600))).isTrue();
	}

	@Test
	@DisplayName("서명 확인: 만료 시각까지는 유효, 지나면 거절. 위조·다른 이벤트·다른 만료 시각·다른 키는 거절")
	void verify() {
		long expires = 1793582400L;
		String signature = this.storage.sign(EVENT_ID, expires);
		Instant atExpiry = Instant.ofEpochSecond(expires);

		assertThat(this.storage.verify(EVENT_ID, expires, signature, atExpiry)).isTrue();
		assertThat(this.storage.verify(EVENT_ID, expires, signature, atExpiry.plusSeconds(1))).isFalse();
		assertThat(this.storage.verify(EVENT_ID, expires, signature + "x", atExpiry)).isFalse();
		assertThat(this.storage.verify(EVENT_ID, expires, null, atExpiry)).isFalse();
		assertThat(this.storage.verify("00000000-0000-4000-8000-000000000000", expires, signature, atExpiry)).isFalse();
		// 만료 시각을 늘려 붙이면 서명이 맞지 않음
		assertThat(this.storage.verify(EVENT_ID, expires + 3600, signature, atExpiry)).isFalse();
		LocalClipStorage otherKey = new LocalClipStorage(this.dir, SECRET.replace('0', '9'), "http://localhost:8080");
		assertThat(otherKey.verify(EVENT_ID, expires, signature, atExpiry)).isFalse();
	}

	@Test
	@DisplayName("read: 저장한 파일 내용을 돌려주고, 없는 키는 빈 값 (BE-10 내보내기)")
	void read() throws IOException {
		byte[] bytes = "clip-bytes".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		this.storage.store("clips/a.mp4", new ByteArrayResource(bytes), bytes.length);

		try (java.io.InputStream in = this.storage.read("clips/a.mp4").orElseThrow()) {
			assertThat(in.readAllBytes()).isEqualTo(bytes);
		}
		assertThat(this.storage.read("clips/missing.mp4")).isEmpty();
	}

}
