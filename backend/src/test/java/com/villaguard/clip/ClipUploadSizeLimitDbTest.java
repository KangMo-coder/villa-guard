package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * 실제 Tomcat으로 multipart 크기 한도를 확인한다 (architecture 143줄, application.yml).
 * MockMvc는 multipart 한도(spring.servlet.multipart.*)를 적용하지 않아서 이 테스트만 서버를 띄운다.
 * <ul>
 * <li>파일 50MB(52,428,800바이트) 딱 맞으면 201</li>
 * <li>50MB를 넘으면 413 PAYLOAD_TOO_LARGE. 연결이 끊기지 않고 JSON 응답을 받아야 한다(server.tomcat.max-swallow-size)</li>
 * </ul>
 * 큰 본문을 두 번 보내서 다른 DB 테스트보다 오래 걸린다(수 초).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ClipUploadSizeLimitDbTest extends WorkerApiDbTestSupport {

	private static final String STARTED_AT = "2027-01-01T10:00:00+09:00";

	@LocalServerPort
	private int port;

	@Autowired
	private ClipProperties clipProperties;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

	@AfterEach
	void deleteTestClips() throws IOException {
		for (int n : new int[] { 911, 912 }) {
			Files.deleteIfExists(this.clipProperties.local().dirPath().resolve(ClipStorage.clipKey(testEventId(n))));
		}
	}

	private HttpResponse<String> upload(String eventId, byte[] clip) throws Exception {
		String boundary = "----villa" + UUID.randomUUID();
		ByteArrayOutputStream body = new ByteArrayOutputStream(clip.length + 1024);
		writeField(body, boundary, "clip_started_at", "2027-01-01T09:59:55+09:00");
		writeField(body, boundary, "clip_ended_at", "2027-01-01T10:00:48+09:00");
		body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"clip.mp4\"\r\n"
				+ "Content-Type: video/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8));
		body.write(clip);
		body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

		HttpRequest request = HttpRequest
			.newBuilder(URI.create("http://localhost:" + this.port + "/api/events/" + eventId + "/clip"))
			.timeout(Duration.ofSeconds(60))
			.header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
			.header("Content-Type", "multipart/form-data; boundary=" + boundary)
			.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
			.build();
		return this.http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static void writeField(ByteArrayOutputStream body, String boundary, String name, String value)
			throws IOException {
		body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
				+ "\r\n").getBytes(StandardCharsets.UTF_8));
	}

	@Test
	@DisplayName("파일이 정확히 50MB면 201, 임시 파일로 받아 저장된다")
	void exactlyLimit() throws Exception {
		String id = testEventId(911);
		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT));

		HttpResponse<String> response = upload(id, ClipTestFiles.mp4((int) ClipUploadRules.MAX_CLIP_BYTES));

		assertThat(response.statusCode()).isEqualTo(201);
		Map<String, Object> row = this.jdbc.queryForMap("SELECT clip_size_bytes FROM event WHERE id = ?", id);
		assertThat(row.get("clip_size_bytes")).isEqualTo((int) ClipUploadRules.MAX_CLIP_BYTES);
		Path file = this.clipProperties.local().dirPath().resolve(ClipStorage.clipKey(id));
		assertThat(Files.size(file)).isEqualTo(ClipUploadRules.MAX_CLIP_BYTES);
	}

	@Test
	@DisplayName("50MB를 1바이트라도 넘으면 413 PAYLOAD_TOO_LARGE + 계약 문구, 저장하지 않는다")
	void overLimit() throws Exception {
		String id = testEventId(912);
		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT));

		HttpResponse<String> response = upload(id, ClipTestFiles.mp4((int) ClipUploadRules.MAX_CLIP_BYTES + 1));

		assertThat(response.statusCode()).isEqualTo(413);
		assertThat(response.body()).contains("\"code\":\"PAYLOAD_TOO_LARGE\"")
			.contains("클립은 50MB 이하만 올릴 수 있습니다");
		assertThat(this.jdbc.queryForObject("SELECT clip_key FROM event WHERE id = ?", String.class, id)).isNull();
		assertThat(this.clipProperties.local().dirPath().resolve(ClipStorage.clipKey(id))).doesNotExist();
	}

}
