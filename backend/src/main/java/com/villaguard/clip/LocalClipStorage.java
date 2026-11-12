package com.villaguard.clip;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamSource;
import org.springframework.core.io.Resource;

/**
 * 개발용 클립 저장소: 로컬 폴더 + 백엔드 재생 API (architecture 79·121줄, openapi GET /api/clips/{event_id}).
 * <p>
 * &lt;video src&gt;는 Authorization 헤더를 붙일 수 없어서, 재생 URL에 만료 시각(expires)과 서명(signature)을 붙이고
 * 재생 API가 서명을 확인한다. 서명은 HMAC-SHA256(키, "event_id\nexpires")를 Base64 URL(패딩 없음)로 쓴 값이다.
 * 서명에 경로(event_id)가 들어가므로 한 이벤트의 URL로 다른 이벤트 클립을 열 수 없다.
 */
public class LocalClipStorage implements ClipStorage {

	private static final String HMAC = "HmacSHA256";

	private final Path root;

	private final SecretKeySpec signingKey;

	private final String publicBaseUrl;

	public LocalClipStorage(Path root, String signingSecret, String publicBaseUrl) {
		this.root = root.toAbsolutePath().normalize();
		this.signingKey = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), HMAC);
		this.publicBaseUrl = publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1)
				: publicBaseUrl;
	}

	/**
	 * 같은 폴더의 임시 파일에 다 쓴 뒤 이름을 바꿔 덮어쓴다. 쓰는 도중에 재생 요청이 와도 이전 파일 전체를 받는다.
	 * Windows에서는 재생 중(파일이 열려 있음)이면 이름 바꾸기가 실패할 수 있다. 그때는 예외가 나가 500이 되고,
	 * 워커는 5xx를 재시도한다(contracts 1.4). 개발용 저장소라 이 정도로 둔다.
	 */
	@Override
	public void store(String key, InputStreamSource content, long size) throws IOException {
		Path target = resolve(key);
		Files.createDirectories(target.getParent());
		Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
		try (InputStream in = content.getInputStream()) {
			Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
			Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		}
		finally {
			Files.deleteIfExists(temp);
		}
	}

	@Override
	public void delete(String key) throws IOException {
		Files.deleteIfExists(resolve(key));
	}

	@Override
	public String playbackUrl(String eventId, String key, Instant expiresAt) {
		long expires = expiresAt.getEpochSecond();
		return this.publicBaseUrl + "/api/clips/" + URLEncoder.encode(eventId, StandardCharsets.UTF_8) + "?expires="
				+ expires + "&signature=" + sign(eventId, expires);
	}

	/**
	 * 재생 URL의 서명과 만료를 확인한다.
	 *
	 * @return 서명이 맞고 아직 만료되지 않았으면 true. 만료 시각과 같은 초까지는 유효
	 */
	public boolean verify(String eventId, long expires, String signature, Instant now) {
		if (signature == null || expires < now.getEpochSecond()) {
			return false;
		}
		byte[] expected = sign(eventId, expires).getBytes(StandardCharsets.US_ASCII);
		// 비교 시간으로 서명을 추측할 수 없게 상수 시간 비교
		return MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.UTF_8));
	}

	@Override
	public Optional<InputStream> read(String key) throws IOException {
		Path path = resolve(key);
		if (!Files.isRegularFile(path)) {
			return Optional.empty();
		}
		try {
			return Optional.of(Files.newInputStream(path));
		}
		catch (NoSuchFileException e) {
			// 확인한 직후 지워진 경우 (30일 삭제와 겹침)
			return Optional.empty();
		}
	}

	/** 저장된 파일. 없으면 빈 값 */
	public Optional<Resource> open(String key) {
		Path path = resolve(key);
		return Files.isRegularFile(path) ? Optional.of(new FileSystemResource(path)) : Optional.empty();
	}

	String sign(String eventId, long expires) {
		try {
			Mac mac = Mac.getInstance(HMAC);
			mac.init(this.signingKey);
			byte[] digest = mac.doFinal((eventId + "\n" + expires).getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
		}
		catch (GeneralSecurityException e) {
			// HmacSHA256은 모든 JDK에 있어야 하는 알고리즘이라 여기에 오지 않는다
			throw new IllegalStateException(e);
		}
	}

	/** 키 → 실제 경로. 키가 저장 폴더 밖을 가리키면(../ 등) 거절한다 */
	private Path resolve(String key) {
		Path path = this.root.resolve(key).normalize();
		if (!path.startsWith(this.root) || path.equals(this.root)) {
			throw new UncheckedIOException(new IOException("저장 폴더 밖의 키: " + key));
		}
		return path;
	}

}
