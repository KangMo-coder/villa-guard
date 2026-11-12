package com.villaguard.operator;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.villaguard.clip.ClipStorage;
import com.villaguard.operator.ExportService.ExportData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 내보내기 ZIP 쓰기 (openapi exportVerdicts).
 * <ul>
 * <li>clips/&lt;event_id&gt;.mp4: 학습 동의 + 재생 가능한 클립. 저장소에 파일이 없으면(지워짐 등) 넣지 않고 그 행의 클립 칸을
 * 비운다</li>
 * <li>events.json(배열) 또는 events.csv: 클립을 먼저 쓴 뒤 마지막에 쓴다. 실제로 넣은 클립만 clip_file이 채워지게</li>
 * </ul>
 * mp4는 이미 압축된 형식이라 ZIP 압축 이득이 거의 없어 압축하지 않고(레벨 0) 넣는다. CPU를 아끼려고.
 */
@Component
public class ExportZipWriter {

	private static final Logger log = LoggerFactory.getLogger(ExportZipWriter.class);

	/** CSV 열. ExportRecord 필드 순서·이름과 같다 */
	static final List<String> CSV_COLUMNS = List.of("event_id", "camera_id", "zone_id", "level", "action",
			"started_at", "ended_at", "confidence", "model_version", "clip_file", "clip_started_at", "clip_ended_at",
			"zone_type", "rect", "door_lock_point", "camera_width", "camera_height", "user_response", "report_reason",
			"report_memo", "training_consent", "operator_decision", "decision_basis", "reviewed_at");

	private final ClipStorage clipStorage;

	private final ObjectMapper jsonMapper;

	public ExportZipWriter(ClipStorage clipStorage, ObjectMapper jsonMapper) {
		this.clipStorage = clipStorage;
		this.jsonMapper = jsonMapper;
	}

	/** ZIP 안 클립 경로 */
	static String clipEntry(String eventId) {
		return "clips/" + eventId + ".mp4";
	}

	public void write(ExportData data, ExportFormat format, OutputStream out) throws IOException {
		ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
		List<ExportRecord> records = new ArrayList<>(data.records().size());
		for (ExportRecord record : data.records()) {
			if (record.clipFile() == null) {
				records.add(record);
				continue;
			}
			records.add(writeClip(zip, record, data.clipKey(record.eventId())) ? record : record.withoutClip());
		}
		zip.setLevel(Deflater.DEFAULT_COMPRESSION);
		zip.putNextEntry(new ZipEntry(format.fileName()));
		if (format == ExportFormat.JSON) {
			zip.write(this.jsonMapper.writeValueAsBytes(records));
		}
		else {
			writeCsv(records, zip);
		}
		zip.closeEntry();
		zip.finish();
		zip.flush();
	}

	/** @return 클립을 넣었으면 true. 저장소에 파일이 없으면 false */
	private boolean writeClip(ZipOutputStream zip, ExportRecord record, String key) throws IOException {
		Optional<InputStream> clip = this.clipStorage.read(key);
		if (clip.isEmpty()) {
			// 업로드 기록은 있는데 파일이 없음 (수동 삭제·저장소 이전 등). 내보내기는 계속한다
			log.warn("내보내기: 클립 파일 없음 event_id={}", record.eventId());
			return false;
		}
		try (InputStream in = clip.get()) {
			zip.setLevel(Deflater.NO_COMPRESSION);
			zip.putNextEntry(new ZipEntry(record.clipFile()));
			in.transferTo(zip);
			zip.closeEntry();
		}
		return true;
	}

	/** RFC 4180 CSV, UTF-8(BOM 없음), 줄바꿈 CRLF. null은 빈 칸. rect·door_lock_point는 JSON 문자열 한 칸 */
	private void writeCsv(List<ExportRecord> records, OutputStream out) throws IOException {
		Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
		writer.write(String.join(",", CSV_COLUMNS));
		writer.write("\r\n");
		for (ExportRecord r : records) {
			List<String> row = List.of(text(r.eventId()), text(r.cameraId()), text(r.zoneId()), text(r.level()),
					text(r.action()), time(r.startedAt()), time(r.endedAt()), r.confidence().toPlainString(),
					text(r.modelVersion()), text(r.clipFile()), time(r.clipStartedAt()), time(r.clipEndedAt()),
					text(r.zoneType()), json(r.rect()), json(r.doorLockPoint()), String.valueOf(r.cameraWidth()),
					String.valueOf(r.cameraHeight()), text(r.userResponse()), text(r.reportReason()),
					text(r.reportMemo()), String.valueOf(r.trainingConsent()), text(r.operatorDecision()),
					text(r.decisionBasis()), time(r.reviewedAt()));
			writer.write(String.join(",", row.stream().map(ExportZipWriter::quote).toList()));
			writer.write("\r\n");
		}
		// ZIP 스트림은 닫지 않고 비우기만 한다 (뒤에서 closeEntry)
		writer.flush();
	}

	private String json(Object value) {
		if (value == null) {
			return "";
		}
		try {
			return this.jsonMapper.writeValueAsString(value);
		}
		catch (RuntimeException e) {
			throw new UncheckedIOException(new IOException("CSV JSON 칸 변환 실패", e));
		}
	}

	private static String text(Object value) {
		return (value == null) ? "" : value.toString();
	}

	private static String time(OffsetDateTime value) {
		return (value == null) ? "" : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(value);
	}

	/** 쉼표·따옴표·줄바꿈이 있으면 따옴표로 감싸고 안의 따옴표는 두 번 쓴다 */
	static String quote(String value) {
		if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0
				&& value.indexOf('\r') < 0) {
			return value;
		}
		return '"' + value.replace("\"", "\"\"") + '"';
	}

}
