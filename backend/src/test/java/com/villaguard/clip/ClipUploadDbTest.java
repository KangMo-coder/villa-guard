package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.stream.Stream;

import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 클립 업로드를 실제 MySQL·로컬 저장소까지 통과시켜 확인한다 (BE-9, contracts 3.3).
 * 저장 폴더는 application-test.yml의 app.clip.local.dir(임시 폴더). 테스트 이벤트의 클립 파일은 끝나면 지운다.
 */
@Testcontainers(disabledWithoutDocker = true)
class ClipUploadDbTest extends WorkerApiDbTestSupport {

	private static final String STARTED_AT = "2027-01-01T10:00:00+09:00";

	@Autowired
	private ClipProperties clipProperties;

	@AfterEach
	void deleteTestClips() throws IOException {
		Path clips = this.clipProperties.local().dirPath().resolve("clips");
		if (!Files.isDirectory(clips)) {
			return;
		}
		try (Stream<Path> files = Files.list(clips)) {
			for (Path file : files.filter((p) -> p.getFileName().toString().startsWith(TEST_ID_PREFIX)).toList()) {
				Files.deleteIfExists(file);
			}
		}
	}

	private String createEvent(int n) throws Exception {
		String id = testEventId(n);
		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", STARTED_AT))
			.andExpect(status().isCreated());
		return id;
	}

	private ResultActions upload(String eventId, byte[] content, String startedAt, String endedAt) throws Exception {
		return this.mockMvc.perform(multipart("/api/events/" + eventId + "/clip")
			.file(new MockMultipartFile("file", "clip.mp4", "video/mp4", content))
			.param("clip_started_at", startedAt)
			.param("clip_ended_at", endedAt)
			.header(WorkerApiKeyFilter.HEADER, WORKER_KEY));
	}

	private Map<String, Object> clipRow(String eventId) {
		return this.jdbc.queryForMap("""
				SELECT clip_key, clip_started_at, clip_ended_at, clip_size_bytes, clip_uploaded_at, clip_deleted_at
				FROM event WHERE id = ?
				""", eventId);
	}

	private Path fileOf(String eventId) {
		return this.clipProperties.local().dirPath().resolve(ClipStorage.clipKey(eventId));
	}

	@Test
	@DisplayName("201 → 파일 저장, event에 키·구간·크기·업로드 시각 기록 (클립 상태 READY)")
	void upload() throws Exception {
		String id = createEvent(901);
		byte[] clip = ClipTestFiles.mp4(2048, (byte) 1);

		upload(id, clip, "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:48+09:00").andExpect(status().isCreated())
			.andExpect(jsonPath("$.event_id").value(id))
			.andExpect(jsonPath("$.clip_ready").value(true));

		Map<String, Object> row = clipRow(id);
		assertThat(row.get("clip_key")).isEqualTo("clips/" + id + ".mp4");
		assertThat(row.get("clip_started_at")).isEqualTo(LocalDateTime.of(2027, 1, 1, 9, 59, 55));
		assertThat(row.get("clip_ended_at")).isEqualTo(LocalDateTime.of(2027, 1, 1, 10, 0, 48));
		assertThat(row.get("clip_size_bytes")).isEqualTo(2048);
		assertThat(row.get("clip_uploaded_at")).isNotNull();
		assertThat(row.get("clip_deleted_at")).isNull();
		assertThat(Files.readAllBytes(fileOf(id))).isEqualTo(clip);
	}

	@Test
	@DisplayName("같은 이벤트에 다시 올리면 파일과 값을 덮어쓴다 (재시도 안전)")
	void reupload() throws Exception {
		String id = createEvent(902);
		upload(id, ClipTestFiles.mp4(4096, (byte) 1), "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:20+09:00")
			.andExpect(status().isCreated());

		byte[] second = ClipTestFiles.mp4(1024, (byte) 2);
		upload(id, second, "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:48+09:00").andExpect(status().isCreated());

		Map<String, Object> row = clipRow(id);
		assertThat(row.get("clip_size_bytes")).isEqualTo(1024);
		assertThat(row.get("clip_ended_at")).isEqualTo(LocalDateTime.of(2027, 1, 1, 10, 0, 48));
		assertThat(Files.readAllBytes(fileOf(id))).isEqualTo(second);
	}

	@Test
	@DisplayName("종료된(ENDED) 이벤트에도 받는다 (contracts 3.3)")
	void endedEvent() throws Exception {
		String id = createEvent(903);
		this.mockMvc
			.perform(patch("/api/events/" + id).header(WorkerApiKeyFilter.HEADER, WORKER_KEY)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"ended_at\": \"2027-01-01T10:00:43+09:00\"}"))
			.andExpect(status().isOk());

		upload(id, ClipTestFiles.mp4(512), "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:48+09:00")
			.andExpect(status().isCreated());
		assertThat(clipRow(id).get("clip_key")).isNotNull();
	}

	@Test
	@DisplayName("보관 만료로 표시된 이벤트에 다시 올리면 만료 표시를 지운다 (파일이 다시 있으므로 READY)")
	void reuploadAfterExpired() throws Exception {
		String id = createEvent(904);
		upload(id, ClipTestFiles.mp4(512), "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:48+09:00")
			.andExpect(status().isCreated());
		this.jdbc.update("UPDATE event SET clip_deleted_at = clip_uploaded_at WHERE id = ?", id);

		upload(id, ClipTestFiles.mp4(512), "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:48+09:00")
			.andExpect(status().isCreated());
		assertThat(clipRow(id).get("clip_deleted_at")).isNull();
	}

	@Test
	@DisplayName("없는 이벤트는 404이고 파일을 저장하지 않는다")
	void unknownEvent() throws Exception {
		String id = testEventId(905);
		upload(id, ClipTestFiles.mp4(512), "2027-01-01T09:59:55+09:00", "2027-01-01T10:00:48+09:00")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		assertThat(fileOf(id)).doesNotExist();
	}

}
