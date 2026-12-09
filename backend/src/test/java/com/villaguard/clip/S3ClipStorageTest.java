package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import org.springframework.core.io.ByteArrayResource;

/**
 * S3 클립 저장소 (D-14). 실제 S3에는 붙지 않는다.
 * 서명 URL은 네트워크 없이 계산되므로 테스트용 고정 자격 증명으로 실제 SDK 서명기를 돌려 확인하고,
 * 업로드·삭제는 S3 클라이언트 목으로 요청 내용만 확인한다. 실제 버킷 읽기·쓰기는 배포에서 인스턴스 프로파일로 확인한다.
 */
class S3ClipStorageTest {

	private static final String BUCKET = "villa-guard-test-bucket";

	private static final String EVENT_ID = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10";

	private static final String KEY = ClipStorage.clipKey(EVENT_ID);

	private static final Instant NOW = Instant.now();

	private S3Client client;

	private S3Presigner presigner;

	private S3ClipStorage storage;

	@BeforeEach
	void setUp() {
		this.client = mock(S3Client.class);
		this.presigner = S3Presigner.builder()
			.region(Region.AP_NORTHEAST_2)
			// 테스트용 가짜 키 (실제 키 아님). 서명 계산에만 쓴다
			.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIATESTONLY0000000", "test-only-secret")))
			.build();
		this.storage = new S3ClipStorage(this.client, this.presigner, BUCKET, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@AfterEach
	void tearDown() {
		this.presigner.close();
	}

	@Test
	@DisplayName("서명 URL: 버킷·키 GET, 유효시간 600초, 응답 Content-Type video/mp4")
	void playbackUrl() {
		String url = this.storage.playbackUrl(EVENT_ID, KEY, NOW.plusSeconds(600));

		URI parsed = URI.create(url);
		assertThat(parsed.getScheme()).isEqualTo("https");
		assertThat(url).contains(BUCKET).contains("/clips/" + EVENT_ID + ".mp4");
		assertThat(parsed.getRawQuery()).contains("X-Amz-Expires=600")
			.contains("X-Amz-Signature=")
			.contains("response-content-type=video%2Fmp4");
	}

	@Test
	@DisplayName("만료 시각이 이미 지났어도 유효시간 1초로 만든다(0·음수 방지)")
	void playbackUrlMinimumDuration() {
		String url = this.storage.playbackUrl(EVENT_ID, KEY, NOW.minusSeconds(5));
		assertThat(URI.create(url).getRawQuery()).containsPattern("X-Amz-Expires=1(&|$)");
	}

	@Test
	@DisplayName("저장: 같은 키에 PUT(덮어쓰기), Content-Type video/mp4, 길이 지정. 재시도 때마다 처음부터 다시 읽는다")
	void store() throws IOException {
		byte[] data = ClipTestFiles.mp4(300);

		this.storage.store(KEY, new ByteArrayResource(data), data.length);

		ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
		ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
		verify(this.client).putObject(request.capture(), body.capture());
		assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
		assertThat(request.getValue().key()).isEqualTo(KEY);
		assertThat(request.getValue().contentType()).isEqualTo("video/mp4");
		assertThat(body.getValue().optionalContentLength()).contains((long) data.length);
		for (int attempt = 0; attempt < 2; attempt++) {
			try (InputStream in = body.getValue().contentStreamProvider().newStream()) {
				assertThat(in.readAllBytes()).isEqualTo(data);
			}
		}
	}

	@Test
	@DisplayName("삭제: 버킷·키로 DeleteObject, 요청 시간 제한 10초 (잠금을 오래 쥐지 않게, BE-19)")
	void delete() {
		this.storage.delete(KEY);

		ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
		verify(this.client).deleteObject(request.capture());
		assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
		assertThat(request.getValue().key()).isEqualTo(KEY);
		assertThat(request.getValue().overrideConfiguration().orElseThrow().apiCallTimeout())
			.contains(Duration.ofSeconds(10));
	}

	@Test
	@DisplayName("S3 오류는 HTTP 상태·오류 코드만 담은 ClipStorageException으로 바꾼다. ARN·버킷 이름이 든 원래 메시지와 원인은 붙이지 않음")
	void storeFailureIsSummarized() {
		String leaky = "User: arn:aws:sts::123456789012:assumed-role/villa-guard-ec2/i-0abc is not authorized to perform: "
				+ "s3:PutObject on resource: arn:aws:s3:::" + BUCKET + "/" + KEY;
		// 실제 SDK의 S3Exception.builder().build()는 AwsServiceException 타입으로 돌려준다
		AwsServiceException denied = S3Exception.builder()
			.statusCode(403)
			.awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").errorMessage(leaky).build())
			.message(leaky)
			.build();
		given(this.client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).willThrow(denied);
		byte[] data = ClipTestFiles.mp4(10);

		assertThatThrownBy(() -> this.storage.store(KEY, new ByteArrayResource(data), data.length))
			.isInstanceOf(ClipStorageException.class)
			.hasMessage("S3 PutObject 실패 (HTTP 403, AccessDenied)")
			.hasNoCause();
	}

	@Test
	@DisplayName("S3 응답이 아닌 오류(자격 증명·네트워크)는 예외 종류만 남긴다")
	void clientFailureIsSummarized() {
		given(this.client.deleteObject(any(DeleteObjectRequest.class)))
			.willThrow(SdkClientException.create("Unable to load credentials for arn:aws:iam::123456789012:role/x"));

		assertThatThrownBy(() -> this.storage.delete(KEY)).isInstanceOf(ClipStorageException.class)
			.hasMessage("S3 DeleteObject 실패 (software.amazon.awssdk.core.exception.SdkClientException)")
			.hasNoCause();
	}

	@Test
	@DisplayName("close()는 서명기와 클라이언트를 닫는다")
	void close() {
		S3Presigner mockPresigner = mock(S3Presigner.class);
		new S3ClipStorage(this.client, mockPresigner, BUCKET, Clock.systemUTC()).close();
		verify(mockPresigner).close();
		verify(this.client).close();
		verify(this.client, org.mockito.Mockito.never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
	}

	@Test
	@DisplayName("read: 버킷·키로 GetObject, 없는 키(NoSuchKey)는 빈 값, 그 밖의 실패는 요약 예외 (BE-10 내보내기)")
	void read() throws IOException {
		byte[] bytes = "clip-bytes".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		ResponseInputStream<GetObjectResponse> body = new ResponseInputStream<>(GetObjectResponse.builder().build(),
				AbortableInputStream.create(new java.io.ByteArrayInputStream(bytes)));
		given(this.client.getObject(any(GetObjectRequest.class))).willReturn(body);

		try (InputStream in = this.storage.read(KEY).orElseThrow()) {
			assertThat(in.readAllBytes()).isEqualTo(bytes);
		}
		ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
		verify(this.client).getObject(request.capture());
		assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
		assertThat(request.getValue().key()).isEqualTo(KEY);
	}

	@Test
	@DisplayName("read: NoSuchKey면 빈 값")
	void readMissing() {
		given(this.client.getObject(any(GetObjectRequest.class)))
			.willThrow(NoSuchKeyException.builder().statusCode(404).message("missing").build());

		assertThat(this.storage.read(KEY)).isEmpty();
	}

	@Test
	@DisplayName("read: 권한 오류 등은 ClipStorageException(요약만, 메시지 본문 제외)")
	void readDenied() {
		given(this.client.getObject(any(GetObjectRequest.class))).willThrow(S3Exception.builder()
			.statusCode(403)
			.awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").errorMessage("arn:aws:iam::123456789012:role/x").build())
			.build());

		assertThatThrownBy(() -> this.storage.read(KEY)).isInstanceOf(ClipStorageException.class)
			.hasMessageContaining("GetObject")
			.hasMessageContaining("AccessDenied")
			.hasMessageNotContaining("arn:aws");
	}

}
