package com.villaguard.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.villaguard.camera.CameraConfigResponse;
import com.villaguard.camera.CameraConfigService;
import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.web.PageResponse;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.user.UnitRef;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * A06 감시영역 조회·생성·수정 (D-04, D-16, tables.md 1.2·3.7). 각 테스트는 롤백된다.
 * 같은 카메라에서 생성·수정이 동시에 도는 경우는 커밋이 필요해서 {@link ZoneConcurrencyDbTest}에서 본다.
 * 기본 시드: cam-01(zone-201-door → 201호), cam-02(zone-202-door·zone-202-back → 202호, zone-common-entrance 공용).
 * 공동현관은 V1.3에서 cam-01 → cam-02로 옮김(시연 영상 구도).
 * 세대 id: 101호 1, 201호 2, 202호 3, 102호 4.
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class ZoneServiceDbTest extends MySqlTestSupport {

	@Autowired
	private ZoneService zoneService;

	@Autowired
	private CameraConfigService cameraConfigService;

	@Autowired
	private JdbcTemplate jdbc;

	private static RectDto rect(String x, String y, String w, String h) {
		return new RectDto(new BigDecimal(x), new BigDecimal(y), new BigDecimal(w), new BigDecimal(h));
	}

	private static PointDto point(String x, String y) {
		return new PointDto(new BigDecimal(x), new BigDecimal(y));
	}

	private static ZoneCreateRequest privateRequest(String zoneId, String cameraId, long unitId) {
		return new ZoneCreateRequest(zoneId, cameraId, "새 영역", ZoneType.PRIVATE, rect("0.1", "0.1", "0.2", "0.3"),
				point("0.2", "0.2"), List.of(unitId));
	}

	private LocalDateTime configUpdatedAt(String cameraId) {
		return this.jdbc.queryForObject("SELECT config_updated_at FROM camera WHERE id = ?", LocalDateTime.class,
				cameraId);
	}

	private List<Long> mappedUnits(String zoneId) {
		return this.jdbc.queryForList("SELECT unit_id FROM zone_unit WHERE zone_id = ? ORDER BY unit_id", Long.class,
				zoneId);
	}

	private static void assertInvalid(ThrowingCallable call, String field) {
		assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, (e) -> {
			assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
			assertThat(e.getErrors()).extracting((fe) -> fe.field()).containsExactly(field);
		});
	}

	@Nested
	@DisplayName("생성")
	class Create {

		@Test
		@DisplayName("세대 전용: 영역·매핑 저장, config_updated_at이 올라가고 워커 config에 바로 나온다")
		void privateZone() {
			LocalDateTime before = configUpdatedAt("cam-02");

			ZoneResponse created = ZoneServiceDbTest.this.zoneService
				.create(privateRequest("zone-202-window", "cam-02", 3L));

			assertThat(created.zoneId()).isEqualTo("zone-202-window");
			assertThat(created.cameraId()).isEqualTo("cam-02");
			assertThat(created.units()).containsExactly(new UnitRef(3L, "202호"));
			assertThat(created.createdAt()).isNotNull();
			assertThat(mappedUnits("zone-202-window")).containsExactly(3L);
			assertThat(configUpdatedAt("cam-02")).isAfter(before);

			CameraConfigResponse config = ZoneServiceDbTest.this.cameraConfigService.getConfig("cam-02");
			assertThat(config.zones()).extracting(CameraConfigResponse.ZoneConfig::zoneId).contains("zone-202-window");
		}

		@Test
		@DisplayName("공용 담장: 도어락 null, 세대 매핑 없음 (D-16)")
		void commonWall() {
			ZoneResponse created = ZoneServiceDbTest.this.zoneService.create(new ZoneCreateRequest("zone-common-wall",
					"cam-01", "담장", ZoneType.COMMON, rect("0", "0", "1", "0.25"), null, List.of()));

			assertThat(created.doorLockPoint()).isNull();
			assertThat(created.units()).isEmpty();
			assertThat(mappedUnits("zone-common-wall")).isEmpty();
		}

		@Test
		@DisplayName("긴 소수는 4자리로 저장 (사각형 버림, 도어락 반올림)")
		void scale() {
			ZoneServiceDbTest.this.zoneService.create(new ZoneCreateRequest("zone-common-gate", "cam-01", "대문",
					ZoneType.COMMON, rect("0.33335", "0.1", "0.66665", "0.2"), point("0.55555", "0.1"), null));

			assertThat(ZoneServiceDbTest.this.jdbc.queryForObject(
					"SELECT rect_x + rect_width FROM zone WHERE id = 'zone-common-gate'", BigDecimal.class))
				.isEqualByComparingTo("0.9999");
			assertThat(ZoneServiceDbTest.this.jdbc
				.queryForObject("SELECT door_lock_x FROM zone WHERE id = 'zone-common-gate'", BigDecimal.class))
				.isEqualByComparingTo("0.5556");
		}

		@Test
		@DisplayName("같은 zone_id: 409 ZONE_ALREADY_EXISTS")
		void duplicate() {
			assertThatThrownBy(() -> ZoneServiceDbTest.this.zoneService.create(privateRequest("zone-201-door", "cam-01", 2L)))
				.isInstanceOfSatisfying(ApiException.class,
						(e) -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ZONE_ALREADY_EXISTS));
		}

		@Test
		@DisplayName("없는 카메라·세대: 400 (camera_id / unit_ids)")
		void unknownReferences() {
			assertInvalid(() -> ZoneServiceDbTest.this.zoneService.create(privateRequest("zone-x", "cam-99", 2L)),
					"camera_id");
			assertInvalid(() -> ZoneServiceDbTest.this.zoneService.create(privateRequest("zone-x", "cam-01", 999L)),
					"unit_ids");
		}

		@Test
		@DisplayName("세대 전용 영역에 여러 세대 (다중 선택, D-04): 두 집 현관이 한 영역에 같이 찍히는 경우")
		void multipleUnits() {
			ZoneResponse created = ZoneServiceDbTest.this.zoneService.create(new ZoneCreateRequest("zone-101-201-hall",
					"cam-01", "101·201호 복도", ZoneType.PRIVATE, rect("0.6", "0.1", "0.3", "0.6"), point("0.7", "0.4"),
					List.of(2L, 1L)));

			assertThat(created.units()).containsExactly(new UnitRef(1L, "101호"), new UnitRef(2L, "201호"));
			assertThat(mappedUnits("zone-101-201-hall")).containsExactly(1L, 2L);
		}

		@Test
		@DisplayName("여러 세대 중 하나라도 없으면 400이고 아무것도 저장하지 않음")
		void oneUnknownAmongMany() {
			assertInvalid(() -> ZoneServiceDbTest.this.zoneService.create(new ZoneCreateRequest("zone-x-hall", "cam-01",
					"복도", ZoneType.PRIVATE, rect("0.6", "0.1", "0.3", "0.6"), point("0.7", "0.4"), List.of(1L, 999L))),
					"unit_ids");
			assertThat(ZoneServiceDbTest.this.jdbc.queryForObject("SELECT COUNT(*) FROM zone WHERE id = 'zone-x-hall'",
					Integer.class))
				.isZero();
		}

		@Test
		@DisplayName("공용 영역에 세대를 넣으면 서비스에서도 400 (unit_ids)")
		void commonWithUnit() {
			assertInvalid(() -> ZoneServiceDbTest.this.zoneService.create(new ZoneCreateRequest("zone-common-x",
					"cam-01", "공용", ZoneType.COMMON, rect("0", "0", "0.5", "0.5"), null, List.of(2L))), "unit_ids");
		}

	}

	@Nested
	@DisplayName("수정")
	class Update {

		@Test
		@DisplayName("사각형·이름 수정: 저장되고 config_updated_at이 올라간다. 같은 세대는 다시 매핑")
		void rectAndName() {
			LocalDateTime before = configUpdatedAt("cam-01");

			ZoneResponse updated = ZoneServiceDbTest.this.zoneService.update("zone-201-door",
					new ZoneUpdateRequest("201호 현관문", ZoneType.PRIVATE, rect("0.4", "0.2", "0.25", "0.5"),
							point("0.5", "0.45"), List.of(2L)));

			assertThat(updated.name()).isEqualTo("201호 현관문");
			assertThat(updated.rect().width()).isEqualByComparingTo("0.25");
			assertThat(updated.units()).containsExactly(new UnitRef(2L, "201호"));
			assertThat(mappedUnits("zone-201-door")).containsExactly(2L);
			assertThat(configUpdatedAt("cam-01")).isAfter(before);
		}

		@Test
		@DisplayName("세대 전용 → 공용: 이 영역의 매핑만 지워지고 같은 카메라의 다른 영역은 그대로")
		void privateToCommon() {
			ZoneServiceDbTest.this.zoneService.update("zone-202-back",
					new ZoneUpdateRequest("뒷마당", ZoneType.COMMON, rect("0.7", "0.2", "0.25", "0.55"), null, List.of()));

			assertThat(mappedUnits("zone-202-back")).isEmpty();
			assertThat(mappedUnits("zone-202-door")).containsExactly(3L);
			assertThat(ZoneServiceDbTest.this.jdbc
				.queryForObject("SELECT type FROM zone WHERE id = 'zone-202-back'", String.class)).isEqualTo("COMMON");
		}

		@Test
		@DisplayName("대상 세대를 다른 세대로 바꿀 수 있다")
		void changeOnlyPrivateZoneUnit() {
			ZoneServiceDbTest.this.zoneService.update("zone-201-door", new ZoneUpdateRequest("101호 현관",
					ZoneType.PRIVATE, rect("0.4", "0.2", "0.2", "0.5"), point("0.5", "0.45"), List.of(1L)));

			assertThat(mappedUnits("zone-201-door")).containsExactly(1L);
		}

		@Test
		@DisplayName("세대 1개 → 2개로 바꾸면 이 영역의 매핑만 바뀌고 같은 카메라의 다른 영역은 그대로")
		void toMultipleUnits() {
			ZoneServiceDbTest.this.zoneService.update("zone-202-back", new ZoneUpdateRequest("뒷문", ZoneType.PRIVATE,
					rect("0.7", "0.2", "0.25", "0.55"), point("0.8", "0.48"), List.of(3L, 4L)));

			assertThat(mappedUnits("zone-202-back")).containsExactly(3L, 4L);
			assertThat(mappedUnits("zone-202-door")).containsExactly(3L);
		}

		@Test
		@DisplayName("없는 세대로 바꾸면 400이고 기존 매핑은 그대로")
		void unknownUnitKeepsMapping() {
			assertInvalid(() -> ZoneServiceDbTest.this.zoneService.update("zone-202-back", new ZoneUpdateRequest(
					"뒷문", ZoneType.PRIVATE, rect("0.7", "0.2", "0.25", "0.55"), point("0.8", "0.48"), List.of(999L))),
					"unit_ids");
			assertThat(mappedUnits("zone-202-back")).containsExactly(3L);
		}

		@Test
		@DisplayName("같은 초에 두 번 바꿔도 config_updated_at은 매번 올라간다 (워커가 변경을 놓치지 않게)")
		void touchTwice() {
			ZoneUpdateRequest request = new ZoneUpdateRequest("공동현관", ZoneType.COMMON,
					rect("0.05", "0.1", "0.3", "0.8"), point("0.21", "0.52"), List.of());
			ZoneServiceDbTest.this.zoneService.update("zone-common-entrance", request);
			LocalDateTime first = configUpdatedAt("cam-02");
			ZoneServiceDbTest.this.zoneService.update("zone-common-entrance", request);

			assertThat(configUpdatedAt("cam-02")).isAfter(first);
		}

		@Test
		@DisplayName("없는 영역: 404")
		void notFound() {
			assertThatThrownBy(() -> ZoneServiceDbTest.this.zoneService.update("zone-x", new ZoneUpdateRequest("x",
					ZoneType.COMMON, rect("0", "0", "0.5", "0.5"), null, List.of())))
				.isInstanceOfSatisfying(ApiException.class,
						(e) -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
		}

	}

	@Nested
	@DisplayName("조회")
	class Read {

		@Test
		@DisplayName("카메라별 목록: 대상 세대 포함, 공용은 빈 배열")
		void listByCamera() {
			PageResponse<ZoneResponse> page = ZoneServiceDbTest.this.zoneService.list("cam-02", 0, 20);

			assertThat(page.totalCount()).isEqualTo(3);
			assertThat(page.items()).extracting(ZoneResponse::zoneId)
				.containsExactly("zone-202-back", "zone-202-door", "zone-common-entrance");
			assertThat(page.items().get(0).units()).containsExactly(new UnitRef(3L, "202호"));
			assertThat(page.items().get(2).units()).isEmpty();
			assertThat(page.items().get(2).doorLockPoint().x()).isEqualByComparingTo("0.21");
		}

		@Test
		@DisplayName("카메라를 고르지 않으면 전체 (카메라·id 순)")
		void listAll() {
			assertThat(ZoneServiceDbTest.this.zoneService.list(null, 0, 20).items()).extracting(ZoneResponse::zoneId)
				.containsExactly("zone-201-door", "zone-202-back", "zone-202-door", "zone-common-entrance");
		}

		@Test
		@DisplayName("한 개 조회와 404")
		void get() {
			assertThat(ZoneServiceDbTest.this.zoneService.get("zone-202-door").units())
				.containsExactly(new UnitRef(3L, "202호"));
			assertThatThrownBy(() -> ZoneServiceDbTest.this.zoneService.get("zone-x"))
				.isInstanceOfSatisfying(ApiException.class,
						(e) -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
		}

	}

}
