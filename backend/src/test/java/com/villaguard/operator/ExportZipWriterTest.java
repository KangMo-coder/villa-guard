package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.clip.ClipStorage;
import com.villaguard.clip.LocalClipStorage;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ResponseType;
import com.villaguard.event.VerdictType;
import com.villaguard.operator.ExportService.ExportData;
import com.villaguard.support.WebSecurityTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 내보내기 ZIP 내용 (openapi exportVerdicts, ExportRecord). 앱과 같은 Jackson 설정(snake_case, null 유지)을 쓰려고
 * WebSecurityTestSupport 컨텍스트의 JsonMapper를 받는다. 클립 저장소는 임시 폴더의 로컬 저장소.
 */
class ExportZipWriterTest extends WebSecurityTestSupport {

	private static final String WITH_CLIP = "e0000000-0000-4000-8000-000000000004";

	private static final String NO_CLIP = "e0000000-0000-4000-8000-000000000005";

	private static final byte[] CLIP_BYTES = "fake-mp4-bytes".getBytes(StandardCharsets.US_ASCII);

	@Autowired
	private JsonMapper jsonMapper;

	@TempDir
	Path clipRoot;

	private LocalClipStorage storage;

	private ExportZipWriter writer;

	@BeforeEach
	void setUpWriter() {
		this.storage = new LocalClipStorage(this.clipRoot, "test-signing-secret", "http://localhost:8080");
		this.writer = new ExportZipWriter(this.storage, this.jsonMapper);
	}

	/** clip이 false면 학습 미동의 행 (ExportService처럼 클립·신고 사유·설명을 비움) */
	private static ExportRecord record(String eventId, boolean clip, String memo) {
		OffsetDateTime started = OffsetDateTime.parse("2026-11-02T22:14:05+09:00");
		return new ExportRecord(eventId, "cam-01", "zone-201-door", EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT,
				started, started.plusSeconds(43), new BigDecimal("0.912"), "0.1.0",
				clip ? ExportZipWriter.clipEntry(eventId) : null, clip ? started.minusSeconds(5) : null,
				clip ? started.plusSeconds(48) : null, ZoneType.PRIVATE,
				new RectDto(new BigDecimal("0.42"), new BigDecimal("0.1"), new BigDecimal("0.3"),
						new BigDecimal("0.8")),
				new PointDto(new BigDecimal("0.55"), new BigDecimal("0.5")), 1920, 1080, ResponseType.NORMAL,
				clip ? ReportReason.RESIDENT_ENTRY : null, clip ? memo : null, clip, VerdictType.FALSE_POSITIVE, "가족 귀가",
				OffsetDateTime.parse("2026-11-03T09:05:00+09:00"));
	}

	private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
			ZipEntry entry;
			while ((entry = in.getNextEntry()) != null) {
				entries.put(entry.getName(), in.readAllBytes());
			}
		}
		return entries;
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> rows(byte[] json) {
		return this.jsonMapper.readValue(json, List.class);
	}

	private byte[] write(ExportData data, ExportFormat format) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		this.writer.write(data, format, out);
		return out.toByteArray();
	}

	private void storeClip(String eventId) throws IOException {
		this.storage.store(ClipStorage.clipKey(eventId), new ByteArrayResource(CLIP_BYTES), CLIP_BYTES.length);
	}

	@Test
	@DisplayName("JSON: 동의한 클립은 clips/<event_id>.mp4로 들어가고, 행은 ExportRecord 필드 24개(CSV 열과 같은 이름)를 snake_case로 null까지 담는다")
	void json() throws IOException {
		storeClip(WITH_CLIP);
		ExportData data = new ExportData(List.of(record(WITH_CLIP, true, null), record(NO_CLIP, false, null)),
				Map.of(WITH_CLIP, ClipStorage.clipKey(WITH_CLIP)));

		Map<String, byte[]> entries = unzip(write(data, ExportFormat.JSON));

		assertThat(entries.keySet()).containsExactlyInAnyOrder("clips/" + WITH_CLIP + ".mp4", "events.json");
		assertThat(entries.get("clips/" + WITH_CLIP + ".mp4")).isEqualTo(CLIP_BYTES);
		List<Map<String, Object>> rows = rows(entries.get("events.json"));
		assertThat(rows).hasSize(2);
		Map<String, Object> first = rows.get(0);
		assertThat(first.keySet()).containsExactlyInAnyOrderElementsOf(ExportZipWriter.CSV_COLUMNS);
		assertThat(first.get("clip_file")).isEqualTo("clips/" + WITH_CLIP + ".mp4");
		assertThat(first.get("clip_started_at")).isEqualTo("2026-11-02T22:14:00+09:00");
		assertThat(first.get("rect")).isEqualTo(Map.of("x", 0.42, "y", 0.1, "width", 0.3, "height", 0.8));
		assertThat(first.get("door_lock_point")).isEqualTo(Map.of("x", 0.55, "y", 0.5));
		assertThat(first.get("operator_decision")).isEqualTo("FALSE_POSITIVE");
		assertThat(first).containsEntry("report_memo", null);
		Map<String, Object> second = rows.get(1);
		assertThat(second).containsEntry("clip_file", null).containsEntry("clip_started_at", null);
		assertThat(second.get("training_consent")).isEqualTo(false);
	}

	@Test
	@DisplayName("업로드 기록은 있는데 저장소에 파일이 없으면 클립을 빼고 그 행의 클립 칸을 비운다 (내보내기는 계속)")
	void missingClipFile() throws IOException {
		ExportData data = new ExportData(List.of(record(WITH_CLIP, true, null)),
				Map.of(WITH_CLIP, ClipStorage.clipKey(WITH_CLIP)));

		Map<String, byte[]> entries = unzip(write(data, ExportFormat.JSON));

		assertThat(entries.keySet()).containsExactly("events.json");
		Map<String, Object> row = rows(entries.get("events.json")).get(0);
		assertThat(row).containsEntry("clip_file", null)
			.containsEntry("clip_started_at", null)
			.containsEntry("clip_ended_at", null);
		// 동의 여부는 그대로 (파일이 없을 뿐)
		assertThat(row.get("training_consent")).isEqualTo(true);
	}

	@Test
	@DisplayName("대상이 없어도 빈 메타데이터 파일이 든 ZIP (JSON은 [], CSV는 머리글만)")
	void empty() throws IOException {
		ExportData data = new ExportData(List.of(), Map.of());

		assertThat(new String(unzip(write(data, ExportFormat.JSON)).get("events.json"), StandardCharsets.UTF_8))
			.isEqualTo("[]");
		assertThat(new String(unzip(write(data, ExportFormat.CSV)).get("events.csv"), StandardCharsets.UTF_8))
			.isEqualTo(String.join(",", ExportZipWriter.CSV_COLUMNS) + "\r\n");
	}

	@Test
	@DisplayName("CSV: 머리글은 ExportRecord 순서, null은 빈 칸, 쉼표·따옴표·줄바꿈은 따옴표로 감싸고 rect는 JSON 한 칸")
	void csv() throws IOException {
		storeClip(WITH_CLIP);
		ExportData data = new ExportData(
				List.of(record(WITH_CLIP, true, "가족이 \"귀가\", 확인\n완료"), record(NO_CLIP, false, null)),
				Map.of(WITH_CLIP, ClipStorage.clipKey(WITH_CLIP)));

		Map<String, byte[]> entries = unzip(write(data, ExportFormat.CSV));
		String csv = new String(entries.get("events.csv"), StandardCharsets.UTF_8);

		assertThat(entries).containsKey("clips/" + WITH_CLIP + ".mp4");
		assertThat(csv).startsWith(String.join(",", ExportZipWriter.CSV_COLUMNS) + "\r\n");
		assertThat(csv).contains(WITH_CLIP + ",cam-01,zone-201-door,SUSPECT,INTRUSION_ATTEMPT,"
				+ "2026-11-02T22:14:05+09:00,2026-11-02T22:14:48+09:00,0.912,0.1.0,clips/" + WITH_CLIP + ".mp4,"
				+ "2026-11-02T22:14:00+09:00,2026-11-02T22:14:53+09:00,PRIVATE,"
				+ "\"{\"\"x\"\":0.42,\"\"y\"\":0.1,\"\"width\"\":0.3,\"\"height\"\":0.8}\","
				+ "\"{\"\"x\"\":0.55,\"\"y\"\":0.5}\",1920,1080,NORMAL,RESIDENT_ENTRY,"
				+ "\"가족이 \"\"귀가\"\", 확인\n완료\",true,FALSE_POSITIVE,가족 귀가,2026-11-03T09:05:00+09:00\r\n");
		// 미동의 행: clip_file·clip_started_at·clip_ended_at, report_reason·report_memo가 빈 칸
		assertThat(csv).contains("0.912,0.1.0,,,,PRIVATE,");
		assertThat(csv).contains(",1920,1080,NORMAL,,,false,");
	}

	@Test
	@DisplayName("CSV 따옴표 규칙")
	void quote() {
		assertThat(ExportZipWriter.quote("plain")).isEqualTo("plain");
		assertThat(ExportZipWriter.quote("a,b")).isEqualTo("\"a,b\"");
		assertThat(ExportZipWriter.quote("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
		assertThat(ExportZipWriter.quote("line\r\nbreak")).isEqualTo("\"line\r\nbreak\"");
		assertThat(ExportZipWriter.quote("")).isEqualTo("");
	}

}
