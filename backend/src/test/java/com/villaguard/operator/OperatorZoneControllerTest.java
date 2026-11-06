package com.villaguard.operator;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.web.PageResponse;
import com.villaguard.support.WebSecurityTestSupport;
import com.villaguard.user.UnitRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * /api/operator/zones 입력 검증·권한·응답 형식 (A06). 저장·DB 규칙은 ZoneServiceDbTest, 동시 실행은 ZoneConcurrencyDbTest.
 */
class OperatorZoneControllerTest extends WebSecurityTestSupport {

	private static final String URL = "/api/operator/zones";

	private static final String PRIVATE_BODY = """
			{"zone_id": "zone-102-door", "camera_id": "cam-03", "name": "102호 현관", "type": "PRIVATE",
			 "rect": {"x": 0.4, "y": 0.2, "width": 0.2, "height": 0.5},
			 "door_lock_point": {"x": 0.5, "y": 0.45}, "unit_ids": [4]}
			""";

	private static ZoneResponse sample() {
		return new ZoneResponse("zone-102-door", "cam-03", "102호 현관", ZoneType.PRIVATE,
				new RectDto(new BigDecimal("0.4"), new BigDecimal("0.2"), new BigDecimal("0.2"), new BigDecimal("0.5")),
				new PointDto(new BigDecimal("0.5"), new BigDecimal("0.45")), List.of(new UnitRef(4L, "102호")),
				OffsetDateTime.parse("2026-11-03T20:00:00+09:00"), OffsetDateTime.parse("2026-11-03T20:00:00+09:00"));
	}

	private ResultActions postZone(String bearer, String body) throws Exception {
		return this.mockMvc
			.perform(post(URL).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	@DisplayName("생성: 201, 영역·대상 세대·시각")
	void create() throws Exception {
		given(this.zoneService.create(any())).willReturn(sample());

		postZone(bearer(this.operator), PRIVATE_BODY).andExpect(status().isCreated())
			.andExpect(jsonPath("$.zone_id").value("zone-102-door"))
			.andExpect(jsonPath("$.camera_id").value("cam-03"))
			.andExpect(jsonPath("$.type").value("PRIVATE"))
			.andExpect(jsonPath("$.rect.width").value(0.2))
			.andExpect(jsonPath("$.door_lock_point.y").value(0.45))
			.andExpect(jsonPath("$.units[0].unit_id").value(4))
			.andExpect(jsonPath("$.created_at").value("2026-11-03T20:00:00+09:00"));
	}

	@Test
	@DisplayName("필수 칸이 없거나 zone_id 형식이 틀리면 400, 칸 이름은 snake_case")
	void missingFields() throws Exception {
		postZone(bearer(this.operator), """
				{"zone_id": "Zone_102", "type": "PRIVATE", "rect": {"x": 0.4, "y": 0.2, "width": 0.2}}
				""").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[*].field", hasItem("zone_id")))
			.andExpect(jsonPath("$.errors[*].field", hasItem("camera_id")))
			.andExpect(jsonPath("$.errors[*].field", hasItem("name")))
			.andExpect(jsonPath("$.errors[*].field", hasItem("rect.height")));
		then(this.zoneService).should(never()).create(any());
	}

	@Test
	@DisplayName("사각형이 프레임 밖이면 400 (errors[].field = rect)")
	void rectOutOfFrame() throws Exception {
		postZone(bearer(this.operator), PRIVATE_BODY.replace("\"x\": 0.4", "\"x\": 0.9"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors", hasSize(1)))
			.andExpect(jsonPath("$.errors[0].field").value("rect"));
		then(this.zoneService).should(never()).create(any());
	}

	@Test
	@DisplayName("세대 전용에 도어락 위치가 없으면 400 (door_lock_point)")
	void privateWithoutDoorLock() throws Exception {
		postZone(bearer(this.operator), PRIVATE_BODY.replace("{\"x\": 0.5, \"y\": 0.45}", "null"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("door_lock_point"));
	}

	@Test
	@DisplayName("공용 영역에 세대를 지정하면 400 (unit_ids)")
	void commonWithUnits() throws Exception {
		postZone(bearer(this.operator), PRIVATE_BODY.replace("\"PRIVATE\"", "\"COMMON\""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.errors[0].field").value("unit_ids"));
	}

	@Test
	@DisplayName("세대 전용은 여러 세대를 지정할 수 있다 (다중 선택, D-04)")
	void privateWithTwoUnits() throws Exception {
		given(this.zoneService.create(any())).willReturn(sample());

		postZone(bearer(this.operator), PRIVATE_BODY.replace("[4]", "[3, 4]")).andExpect(status().isCreated());
		then(this.zoneService).should().create(any());
	}

	@Test
	@DisplayName("세대 전용에 세대가 없거나 같은 세대가 두 번이면 400 (unit_ids)")
	void privateWithoutOrDuplicateUnits() throws Exception {
		postZone(bearer(this.operator), PRIVATE_BODY.replace("[4]", "[]")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("unit_ids"));
		postZone(bearer(this.operator), PRIVATE_BODY.replace("[4]", "[4, 4]")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("unit_ids"));
		then(this.zoneService).should(never()).create(any());
	}

	@Test
	@DisplayName("영역 유형이 PRIVATE·COMMON이 아니면 400")
	void unknownType() throws Exception {
		postZone(bearer(this.operator), PRIVATE_BODY.replace("\"PRIVATE\"", "\"HALLWAY\""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	@DisplayName("같은 zone_id가 있으면 409 ZONE_ALREADY_EXISTS")
	void duplicate() throws Exception {
		given(this.zoneService.create(any())).willThrow(new ApiException(ErrorCode.ZONE_ALREADY_EXISTS));

		postZone(bearer(this.operator), PRIVATE_BODY).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ZONE_ALREADY_EXISTS"));
	}

	@Test
	@DisplayName("수정: 200. 본문에 zone_id·camera_id가 없어도 된다")
	void update() throws Exception {
		given(this.zoneService.update(eq("zone-102-door"), any())).willReturn(sample());

		this.mockMvc
			.perform(put(URL + "/zone-102-door").header(HttpHeaders.AUTHORIZATION, bearer(this.operator))
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"name": "102호 현관", "type": "COMMON",
						 "rect": {"x": 0.4, "y": 0.2, "width": 0.2, "height": 0.5},
						 "door_lock_point": null, "unit_ids": []}
						"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.zone_id").value("zone-102-door"));
	}

	@Test
	@DisplayName("목록: camera_id·page·size를 서비스에 넘긴다")
	void list() throws Exception {
		given(this.zoneService.list("cam-01", 0, 20)).willReturn(new PageResponse<>(List.of(sample()), 0, 20, 1));

		this.mockMvc.perform(get(URL + "?camera_id=cam-01").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items", hasSize(1)))
			.andExpect(jsonPath("$.total_count").value(1));
	}

	@Test
	@DisplayName("없는 영역: 404")
	void notFound() throws Exception {
		given(this.zoneService.get("zone-x")).willThrow(new ApiException(ErrorCode.NOT_FOUND));

		this.mockMvc.perform(get(URL + "/zone-x").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isNotFound());
	}

	@Test
	@DisplayName("삭제 API는 없다: 405 (event.zone_id FK, api-conventions 9장)")
	void noDelete() throws Exception {
		this.mockMvc.perform(delete(URL + "/zone-201-door").header(HttpHeaders.AUTHORIZATION, bearer(this.operator)))
			.andExpect(status().isMethodNotAllowed())
			.andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
	}

	@Test
	@DisplayName("주민이 감시영역 API를 호출하면 403 (조회·생성·수정 모두)")
	void residentForbidden() throws Exception {
		this.mockMvc.perform(get(URL).header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden());
		postZone(bearer(this.resident), PRIVATE_BODY).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mockMvc
			.perform(put(URL + "/zone-201-door").header(HttpHeaders.AUTHORIZATION, bearer(this.resident))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isForbidden());
		then(this.zoneService).should(never()).create(any());
	}

	@Test
	@DisplayName("카메라·세대 선택 목록도 운영자만 (주민 403)")
	void catalogForbiddenForResident() throws Exception {
		this.mockMvc.perform(get("/api/operator/cameras").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden());
		this.mockMvc.perform(get("/api/operator/units").header(HttpHeaders.AUTHORIZATION, bearer(this.resident)))
			.andExpect(status().isForbidden());
	}

}
