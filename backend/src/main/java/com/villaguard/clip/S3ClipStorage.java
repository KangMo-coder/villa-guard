package com.villaguard.clip;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.springframework.core.io.InputStreamSource;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * 배포용 클립 저장소: S3 (D-14, architecture 135·141줄, deploy.md).
 * <ul>
 * <li>버킷은 퍼블릭 차단·SSE-S3(버킷 기본 암호화). 액세스 키를 발급할 수 없어 EC2 인스턴스 프로파일로만 접근한다.
 * 자격 증명은 AWS SDK 기본 순서가 인스턴스 프로파일을 찾는다</li>
 * <li>재생은 S3 서명 URL(GET)로 브라우저가 S3에서 직접 받는다. EC2를 거치지 않아 부담이 없다 (deploy.md)</li>
 * <li>같은 키에 다시 PUT하면 덮어쓴다(버전 관리 꺼짐). 서명 URL은 발급할 때마다 서명 시각이 달라 주소가 바뀌므로
 * 브라우저 캐시에 이전 클립이 남지 않는다</li>
 * <li>PUT·삭제가 실패하면 SDK 예외 대신 {@link ClipStorageException}(요약만)을 던진다. 권한 오류 메시지에 들어 있을 수 있는
 * 역할 ARN·버킷 이름이 로그에 남지 않게 하기 위해서다</li>
 * </ul>
 */
public class S3ClipStorage implements ClipStorage, AutoCloseable {

	private static final String CONTENT_TYPE = "video/mp4";

	/** 서명 URL 유효시간 하한. 만료 직전에 발급돼도 0이나 음수가 되지 않게 */
	private static final Duration MIN_SIGNATURE_DURATION = Duration.ofSeconds(1);

	private final S3Client client;

	private final S3Presigner presigner;

	private final String bucket;

	private final Clock clock;

	S3ClipStorage(S3Client client, S3Presigner presigner, String bucket, Clock clock) {
		this.client = client;
		this.presigner = presigner;
		this.bucket = bucket;
		this.clock = clock;
	}

	/** 설정값으로 클라이언트를 만든다. 리전이 비어 있으면 SDK 기본 순서로 찾는다 */
	public static S3ClipStorage create(ClipProperties.S3 properties, Clock clock) {
		S3ClientBuilder clientBuilder = S3Client.builder();
		S3Presigner.Builder presignerBuilder = S3Presigner.builder();
		String region = properties.region();
		if (region != null && !region.isBlank()) {
			clientBuilder.region(Region.of(region));
			presignerBuilder.region(Region.of(region));
		}
		return new S3ClipStorage(clientBuilder.build(), presignerBuilder.build(), properties.bucket(), clock);
	}

	@Override
	public void store(String key, InputStreamSource content, long size) {
		PutObjectRequest request = PutObjectRequest.builder()
			.bucket(this.bucket)
			.key(key)
			.contentType(CONTENT_TYPE)
			.build();
		// 전송을 재시도할 때마다 파일을 처음부터 다시 읽는다 (InputStream 하나로 보내면 128KiB 넘게 읽은 뒤에는 재시도 불가)
		RequestBody body = RequestBody.fromContentProvider(() -> {
			try {
				return content.getInputStream();
			}
			catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}, size, CONTENT_TYPE);
		try {
			this.client.putObject(request, body);
		}
		catch (SdkException e) {
			throw new ClipStorageException(summarize("PutObject", e));
		}
	}

	/** 버킷에서 직접 받는다 (EC2를 거쳐 ZIP에 넣음). 키가 없으면(NoSuchKey) 빈 값 */
	@Override
	public Optional<InputStream> read(String key) {
		try {
			return Optional.of(this.client.getObject(GetObjectRequest.builder().bucket(this.bucket).key(key).build()));
		}
		catch (NoSuchKeyException e) {
			return Optional.empty();
		}
		catch (SdkException e) {
			throw new ClipStorageException(summarize("GetObject", e));
		}
	}

	/**
	 * 삭제 요청 한 번(재시도 포함)의 최대 시간 (BE-19, #109 호진님 리뷰). 30일 삭제는 이벤트 행을 잠근 채 부르므로
	 * S3가 느려도 잠금·DB 연결을 이 시간 넘게 쥐지 않게 한다. 넘으면 ApiCallTimeoutException(SdkException)으로 실패하고
	 * 다음 실행에서 다시 시도한다. 클라이언트 전체가 아니라 삭제에만 거는 건 50MB 클립 업로드가 끊기지 않게 하려는 것
	 */
	static final Duration DELETE_TIMEOUT = Duration.ofSeconds(10);

	@Override
	public void delete(String key) {
		try {
			this.client.deleteObject(DeleteObjectRequest.builder()
				.bucket(this.bucket)
				.key(key)
				.overrideConfiguration((o) -> o.apiCallTimeout(DELETE_TIMEOUT))
				.build());
		}
		catch (SdkException e) {
			throw new ClipStorageException(summarize("DeleteObject", e));
		}
	}

	/**
	 * 로그용 요약. S3가 응답한 오류면 HTTP 상태와 오류 코드(예: 403 AccessDenied), 아니면(네트워크·자격 증명 등) 예외 종류만.
	 * 오류 메시지 본문은 넣지 않는다(ARN·버킷 이름이 들어갈 수 있음).
	 */
	static String summarize(String operation, SdkException e) {
		if (e instanceof AwsServiceException service) {
			String errorCode = (service.awsErrorDetails() != null) ? service.awsErrorDetails().errorCode() : null;
			return "S3 " + operation + " 실패 (HTTP " + service.statusCode() + ", "
					+ ((errorCode != null) ? errorCode : e.getClass().getSimpleName()) + ")";
		}
		return "S3 " + operation + " 실패 (" + e.getClass().getName() + ")";
	}

	/** S3 서명 URL. 유효시간은 지금부터 expiresAt까지 */
	@Override
	public String playbackUrl(String eventId, String key, Instant expiresAt) {
		Duration duration = Duration.between(this.clock.instant(), expiresAt);
		if (duration.compareTo(MIN_SIGNATURE_DURATION) < 0) {
			duration = MIN_SIGNATURE_DURATION;
		}
		GetObjectRequest getObject = GetObjectRequest.builder()
			.bucket(this.bucket)
			.key(key)
			.responseContentType(CONTENT_TYPE)
			.build();
		GetObjectPresignRequest request = GetObjectPresignRequest.builder()
			.signatureDuration(duration)
			.getObjectRequest(getObject)
			.build();
		return this.presigner.presignGetObject(request).url().toString();
	}

	@Override
	public void close() {
		this.presigner.close();
		this.client.close();
	}

}
