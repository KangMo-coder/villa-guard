package com.villaguard.camera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.support.MySqlTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;

/**
 * 워커 카메라 설정 (contracts 3.4). Must 단계는 기본 시드(V1.1)로 응답한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class CameraConfigServiceDbTest extends MySqlTestSupport {

	@Autowired
	private CameraConfigService service;

	@Test
	@DisplayName("cam-01: contracts 3.4 예시와 같은 영역 2개 (공동현관 도어락 위치 포함)")
	void cam01() {
		CameraConfigResponse config = this.service.getConfig("cam-01");

		assertThat(config.cameraId()).isEqualTo("cam-01");
		assertThat(config.width()).isEqualTo(1920);
		assertThat(config.height()).isEqualTo(1080);
		assertThat(config.updatedAt()).isNotNull();
		assertThat(config.zones()).extracting(CameraConfigResponse.ZoneConfig::zoneId)
			.containsExactly("zone-201-door", "zone-common-entrance");

		CameraConfigResponse.ZoneConfig door = config.zones().get(0);
		assertThat(door.type()).isEqualTo(ZoneType.PRIVATE);
		assertThat(door.rect().x()).isEqualByComparingTo("0.42");
		assertThat(door.rect().height()).isEqualByComparingTo("0.55");
		assertThat(door.doorLockPoint().x()).isEqualByComparingTo("0.55");

		CameraConfigResponse.ZoneConfig entrance = config.zones().get(1);
		assertThat(entrance.type()).isEqualTo(ZoneType.COMMON);
		assertThat(entrance.doorLockPoint().x()).isEqualByComparingTo("0.21");
		assertThat(entrance.doorLockPoint().y()).isEqualByComparingTo("0.52");
	}

	@Test
	@DisplayName("다른 카메라의 영역은 섞이지 않는다 (cam-02는 202호 영역 2개)")
	void cam02() {
		assertThat(this.service.getConfig("cam-02").zones()).extracting(CameraConfigResponse.ZoneConfig::zoneId)
			.containsExactly("zone-202-back", "zone-202-door");
	}

	@Test
	@DisplayName("없는 카메라: 404")
	void unknownCamera() {
		assertThatThrownBy(() -> this.service.getConfig("cam-99")).isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.NOT_FOUND);
	}

}
