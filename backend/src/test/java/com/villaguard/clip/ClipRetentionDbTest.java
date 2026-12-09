package com.villaguard.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.stream.Stream;

import com.villaguard.event.ClipStatus;
import com.villaguard.event.EventRepository;
import com.villaguard.security.WorkerApiKeyFilter;
import com.villaguard.support.WorkerApiDbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 클립 30일 삭제를 실제 MySQL·로컬 저장소까지 통과시켜 확인한다 (BE-19, D-11).
 * <p>
 * 주기 작업은 application-test.yml에서 off로 두고 서비스를 직접 부른다. 시계는 앱의 Clock(실제 시각)이고, 테스트 이벤트의
 * 업로드 시각을 지금보다 31일·29일 앞으로 넣어 보관 기간(30일) 안팎을 만든다. 샘플 시드 이벤트의 클립은 시드를 적용한
 * 때(테스트 컨테이너 기동) 기준 하루 안이라 대상이 되지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
class ClipRetentionDbTest extends WorkerApiDbTestSupport {

	@Autowired
	private ClipRetentionService service;

	@Autowired
	private ClipProperties clipProperties;

	@Autowired
	private EventRepository eventRepository;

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
		postEvent(eventJson(id, "cam-01", "zone-201-door", "SUSPECT", "INTRUSION_ATTEMPT", "2026-10-01T10:00:00+09:00"))
			.andExpect(status().isCreated());
		return id;
	}

	/** 클립을 uploadedAt에 올린 것처럼 DB에 기록하고, withFile이면 저장소에 실제 파일도 둔다 */
	private void clipUploadedAt(String id, LocalDateTime uploadedAt, boolean withFile) throws IOException {
		this.jdbc.update("""
				UPDATE event SET clip_key = ?, clip_started_at = started_at - INTERVAL 5 SECOND,
				  clip_ended_at = started_at + INTERVAL 30 SECOND, clip_size_bytes = 2048, clip_uploaded_at = ?
				WHERE id = ?
				""", ClipStorage.clipKey(id), Timestamp.valueOf(uploadedAt), id);
		if (withFile) {
			Path file = fileOf(id);
			Files.createDirectories(file.getParent());
			Files.write(file, ClipTestFiles.mp4(2048, (byte) 1));
		}
	}

	private Path fileOf(String eventId) {
		return this.clipProperties.local().dirPath().resolve(ClipStorage.clipKey(eventId));
	}

	private Map<String, Object> clipRow(String eventId) {
		return this.jdbc.queryForMap("SELECT clip_key, clip_uploaded_at, clip_deleted_at FROM event WHERE id = ?",
				eventId);
	}

	private static LocalDateTime now() {
		return LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
	}

	@Test
	@DisplayName("31일 전 업로드: 파일을 지우고 clip_deleted_at 기록, 행·clip_key는 남음(EXPIRED). 29일 전은 그대로")
	void deletesOnlyExpired() throws Exception {
		String expired = createEvent(951);
		String kept = createEvent(952);
		clipUploadedAt(expired, now().minusDays(31), true);
		clipUploadedAt(kept, now().minusDays(29), true);
		LocalDateTime before = now();

		ClipRetentionService.Result result = this.service.deleteExpired();

		assertThat(result).isEqualTo(new ClipRetentionService.Result(1, 0, 0));
		assertThat(Files.exists(fileOf(expired))).isFalse();
		Map<String, Object> row = clipRow(expired);
		assertThat(row.get("clip_key")).isEqualTo("clips/" + expired + ".mp4");
		assertThat(((LocalDateTime) row.get("clip_deleted_at"))).isAfterOrEqualTo(before)
			.isBeforeOrEqualTo(now());
		assertThat(this.eventRepository.findById(expired).orElseThrow().getClipStatus()).isEqualTo(ClipStatus.EXPIRED);

		assertThat(Files.exists(fileOf(kept))).isTrue();
		assertThat(clipRow(kept).get("clip_deleted_at")).isNull();
		assertThat(this.eventRepository.findById(kept).orElseThrow().getClipStatus()).isEqualTo(ClipStatus.READY);
	}

	@Test
	@DisplayName("한 번 지운 클립은 다시 대상이 되지 않는다 (두 번째 실행은 0건, 삭제 시각 그대로)")
	void runsOnlyOnce() throws Exception {
		String id = createEvent(953);
		clipUploadedAt(id, now().minusDays(40), true);
		this.service.deleteExpired();
		Object deletedAt = clipRow(id).get("clip_deleted_at");

		ClipRetentionService.Result second = this.service.deleteExpired();

		assertThat(second.total()).isZero();
		assertThat(clipRow(id).get("clip_deleted_at")).isEqualTo(deletedAt);
	}

	@Test
	@DisplayName("클립이 없는 이벤트는 대상이 아니다 (clip_key·clip_deleted_at 모두 NULL 유지)")
	void eventWithoutClipIsIgnored() throws Exception {
		String id = createEvent(954);

		ClipRetentionService.Result result = this.service.deleteExpired();

		assertThat(result.total()).isZero();
		Map<String, Object> row = clipRow(id);
		assertThat(row.get("clip_key")).isNull();
		assertThat(row.get("clip_deleted_at")).isNull();
	}

	@Test
	@DisplayName("저장소에 파일이 이미 없어도(수동 정리 등) 보관 만료로 기록한다")
	void missingFileIsStillMarked() throws Exception {
		String id = createEvent(955);
		clipUploadedAt(id, now().minusDays(31), false);

		ClipRetentionService.Result result = this.service.deleteExpired();

		assertThat(result.deleted()).isEqualTo(1);
		assertThat(clipRow(id).get("clip_deleted_at")).isNotNull();
	}

	@Test
	@DisplayName("보관 만료 뒤 다시 올리면 READY로 돌아오고, 업로드 시각이 새로워져 다음 실행에서 지우지 않는다")
	void reuploadAfterExpiry() throws Exception {
		String id = createEvent(956);
		clipUploadedAt(id, now().minusDays(31), true);
		this.service.deleteExpired();

		this.mockMvc.perform(multipart("/api/events/" + id + "/clip")
			.file(new MockMultipartFile("file", "clip.mp4", "video/mp4", ClipTestFiles.mp4(2048, (byte) 2)))
			.param("clip_started_at", "2026-10-01T09:59:55+09:00")
			.param("clip_ended_at", "2026-10-01T10:00:30+09:00")
			.header(WorkerApiKeyFilter.HEADER, WORKER_KEY)).andExpect(status().isCreated());
		ClipRetentionService.Result result = this.service.deleteExpired();

		assertThat(result.total()).isZero();
		assertThat(Files.exists(fileOf(id))).isTrue();
		assertThat(clipRow(id).get("clip_deleted_at")).isNull();
		assertThat(this.eventRepository.findById(id).orElseThrow().getClipStatus()).isEqualTo(ClipStatus.READY);
	}

	@Test
	@DisplayName("확인 모드: 31일 전 업로드만 대상으로 세고, 파일과 clip_deleted_at은 그대로 둔다")
	void previewKeepsEverything() throws Exception {
		String expired = createEvent(957);
		String kept = createEvent(958);
		clipUploadedAt(expired, now().minusDays(31), true);
		clipUploadedAt(kept, now().minusDays(29), true);

		ClipRetentionService.Preview preview = this.service.previewExpired();

		assertThat(preview.count()).isEqualTo(1);
		assertThat(preview.sampleIds()).containsExactly(expired);
		assertThat(Files.exists(fileOf(expired))).isTrue();
		assertThat(clipRow(expired).get("clip_deleted_at")).isNull();
		assertThat(this.eventRepository.findById(expired).orElseThrow().getClipStatus()).isEqualTo(ClipStatus.READY);
	}

}
