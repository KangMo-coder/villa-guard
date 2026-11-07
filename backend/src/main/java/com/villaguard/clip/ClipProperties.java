package com.villaguard.clip;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 클립 저장소 설정 (app.clip.*, BE-9, D-14, architecture 135·141줄).
 * 개발은 로컬 폴더, 배포는 S3. 어느 쪽인지는 {@link #storage}로 고른다.
 * 저장소별 필수 값은 {@link #validate()}에서 확인한다(쓰지 않는 쪽 값은 비어 있어도 됨).
 *
 * @param storage 저장소 종류. local 또는 s3
 * @param urlTtl 재생 URL 유효시간. openapi 예시(X-Amz-Expires=600)와 같은 10분이 기본값
 * @param local 로컬 폴더 저장소 설정 (storage=local일 때)
 * @param s3 S3 저장소 설정 (storage=s3일 때)
 */
@ConfigurationProperties("app.clip")
public record ClipProperties(StorageType storage, Duration urlTtl, Local local, S3 s3) {

	/** 로컬 재생 URL 서명 키 최소 길이 (JWT 서명 키·워커 키와 같은 기준) */
	static final int MIN_SECRET_LENGTH = 32;

	public ClipProperties {
		if (urlTtl == null) {
			urlTtl = Duration.ofMinutes(10);
		}
	}

	/** 저장소 종류 */
	public enum StorageType {

		/** 개발: 로컬 폴더 + 백엔드 재생 API(GET /api/clips/{event_id}) */
		LOCAL,

		/** 배포: S3 + S3 서명 URL. EC2 인스턴스 프로파일로 접근 (액세스 키 없음, D-14) */
		S3

	}

	/**
	 * @param dir 클립을 저장할 폴더. 키(clips/&lt;event_id&gt;.mp4)가 이 폴더 아래 경로가 된다
	 * @param signingSecret 재생 URL 서명(HMAC-SHA256) 키. 32자 이상. 레포에 넣지 않고 환경 변수 CLIP_URL_SECRET으로 받음
	 * @param publicBaseUrl 재생 URL 앞부분. 브라우저가 백엔드에 닿는 주소 (예: http://localhost:8080)
	 */
	public record Local(String dir, String signingSecret, String publicBaseUrl) {

		/** 저장 폴더 경로 (상대 경로면 앱을 실행한 폴더 기준) */
		public Path dirPath() {
			return Path.of(this.dir);
		}

	}

	/**
	 * @param bucket 버킷 이름 (환경 변수 CLIP_S3_BUCKET)
	 * @param region 리전. 비워 두면 AWS SDK 기본 순서(AWS_REGION 환경 변수 → EC2 인스턴스 메타데이터)로 찾는다
	 */
	public record S3(String bucket, String region) {
	}

	/** 고른 저장소에 필요한 값이 있는지 확인한다. 없으면 기동하지 않는다 */
	public void validate() {
		if (this.storage == null) {
			throw new IllegalStateException("app.clip.storage(CLIP_STORAGE)는 local 또는 s3여야 합니다");
		}
		if (this.urlTtl.isNegative() || this.urlTtl.isZero()) {
			throw new IllegalStateException("app.clip.url-ttl은 0보다 커야 합니다");
		}
		switch (this.storage) {
			case LOCAL -> {
				if (this.local == null || isBlank(this.local.dir()) || isBlank(this.local.publicBaseUrl())) {
					throw new IllegalStateException("app.clip.local.dir·public-base-url이 필요합니다");
				}
				if (this.local.signingSecret() == null || this.local.signingSecret().length() < MIN_SECRET_LENGTH) {
					throw new IllegalStateException("app.clip.local.signing-secret(CLIP_URL_SECRET)는 32자 이상이어야 합니다");
				}
			}
			case S3 -> {
				if (this.s3 == null || isBlank(this.s3.bucket())) {
					throw new IllegalStateException("app.clip.s3.bucket(CLIP_S3_BUCKET)이 필요합니다");
				}
			}
		}
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

}
