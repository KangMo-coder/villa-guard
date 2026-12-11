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
 * <p>
 * 삭제 건수 같은 DB 전체 결과는 비교하지 않고 테스트 이벤트의 파일·clip_deleted_at만 확인한다. 다른 테스트가 30일 지난
 * 클립을 남겨도 깨지지 않게 (#109 호진님 리뷰)
 */
@Testcontainers(disabledWithoutDocker = true)
class ClipRetentionDbTest extends WorkerApiDbTestSupport {

	@Autowired
	private ClipRetentionService service;

	@Autowired
	private ClipProperties clipProperties;

	@Autowired
	private EventRepository eventRepository;

	/** 신고·응답 행을 먼저 지운다. 이벤트는 부모 클래스(WorkerApiDbTestSupport)가 이 메서드 뒤에 지운다 */
	@AfterEach
	void deleteTestReports() {
		this.jdbc.update("DELETE FROM fp_report WHERE event_id LIKE ?", TEST_ID_PREFIX + "%");
		this.jdbc.update("DELETE FROM user_response WHERE event_id LIKE ?", TEST_ID_PREFIX + "%");
	}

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

	/** resident201(user 3)의 NORMAL 응답과 오탐 신고를 넣는다 (ResidentEventFixture.report와 같은 방식) */
	private void report(String eventId, String status) {
		this.jdbc.update("INSERT INTO user_response (event_id, user_id, response, created_at) VALUES (?, 3, 'NORMAL', NOW())",
				eventId);
		Long responseId = this.jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		this.jdbc.update("INSERT INTO fp_report (event_id, response_id, reason, status, created_at) "
				+ "VALUES (?, ?, 'OTHER', ?, NOW())", eventId, responseId, status);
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

		this.service.deleteExpired();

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
	@DisplayName("한 번 지운 클립은 다시 대상이 되지 않는다 (두 번째 실행 뒤에도 삭제 시각 그대로, 대상 목록에 없음)")
	void runsOnlyOnce() throws Exception {
		String id = createEvent(953);
		clipUploadedAt(id, now().minusDays(40), true);
		this.service.deleteExpired();
		Object deletedAt = clipRow(id).get("clip_deleted_at");

		this.service.deleteExpired();

		assertThat(clipRow(id).get("clip_deleted_at")).isEqualTo(deletedAt);
		assertThat(this.service.previewExpired().sampleIds()).doesNotContain(id);
	}

	@Test
	@DisplayName("클립이 없는 이벤트는 대상이 아니다 (clip_key·clip_deleted_at 모두 NULL 유지)")
	void eventWithoutClipIsIgnored() throws Exception {
		String id = createEvent(954);

		this.service.deleteExpired();

		Map<String, Object> row = clipRow(id);
		assertThat(row.get("clip_key")).isNull();
		assertThat(row.get("clip_deleted_at")).isNull();
	}

	@Test
	@DisplayName("저장소에 파일이 이미 없어도(수동 정리 등) 보관 만료로 기록한다")
	void missingFileIsStillMarked() throws Exception {
		String id = createEvent(955);
		clipUploadedAt(id, now().minusDays(31), false);

		this.service.deleteExpired();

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
		this.service.deleteExpired();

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

		assertThat(preview.count()).isGreaterThanOrEqualTo(1);
		assertThat(preview.sampleIds()).contains(expired).doesNotContain(kept);
		assertThat(Files.exists(fileOf(expired))).isTrue();
		assertThat(clipRow(expired).get("clip_deleted_at")).isNull();
		assertThat(this.eventRepository.findById(expired).orElseThrow().getClipStatus()).isEqualTo(ClipStatus.READY);
	}

	@Test
	@DisplayName("확인 모드: 삭제 대상 중 판정 대기(PENDING) 신고가 걸린 건수를 센다. 판정이 끝난 신고·대상이 아닌 이벤트의 신고는 빼고")
	void previewCountsPendingReports() throws Exception {
		String pending = createEvent(961);
		String reviewed = createEvent(962);
		String recent = createEvent(963);
		clipUploadedAt(pending, now().minusDays(31), false);
		clipUploadedAt(reviewed, now().minusDays(31), false);
		clipUploadedAt(recent, now().minusDays(29), false);
		long before = this.service.previewExpired().pendingReports();
		report(pending, "PENDING");
		report(reviewed, "REVIEWED");
		report(recent, "PENDING");

		ClipRetentionService.Preview preview = this.service.previewExpired();

		// 다른 테스트가 남긴 행에 흔들리지 않게 늘어난 만큼만 본다
		assertThat(preview.pendingReports() - before).isEqualTo(1);
	}

}
