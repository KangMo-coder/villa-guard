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
	@DisplayName("cam-01: 시연 영상(COM-5 P1) 기준 화면 전체 영역 1개 (V1.3)")
	void cam01() {
		CameraConfigResponse config = this.service.getConfig("cam-01");

		assertThat(config.cameraId()).isEqualTo("cam-01");
		assertThat(config.width()).isEqualTo(1920);
		assertThat(config.height()).isEqualTo(1080);
		assertThat(config.updatedAt()).isNotNull();
		assertThat(config.zones()).extracting(CameraConfigResponse.ZoneConfig::zoneId).containsExactly("zone-201-door");

		CameraConfigResponse.ZoneConfig door = config.zones().get(0);
		assertThat(door.type()).isEqualTo(ZoneType.PRIVATE);
		assertThat(door.rect().x()).isEqualByComparingTo("0");
		assertThat(door.rect().y()).isEqualByComparingTo("0");
		assertThat(door.rect().width()).isEqualByComparingTo("1");
		assertThat(door.rect().height()).isEqualByComparingTo("1");
		assertThat(door.doorLockPoint().x()).isEqualByComparingTo("0.34");
		assertThat(door.doorLockPoint().y()).isEqualByComparingTo("0.38");
	}

	@Test
	@DisplayName("다른 카메라의 영역은 섞이지 않는다 (cam-02는 202호 영역 2개 + V1.3에서 옮긴 공동현관)")
	void cam02() {
		CameraConfigResponse config = this.service.getConfig("cam-02");

		assertThat(config.zones()).extracting(CameraConfigResponse.ZoneConfig::zoneId)
			.containsExactly("zone-202-back", "zone-202-door", "zone-common-entrance");

		CameraConfigResponse.ZoneConfig entrance = config.zones().get(2);
		assertThat(entrance.type()).isEqualTo(ZoneType.COMMON);
		assertThat(entrance.doorLockPoint().x()).isEqualByComparingTo("0.21");
		assertThat(entrance.doorLockPoint().y()).isEqualByComparingTo("0.52");
	}

	@Test
	@DisplayName("없는 카메라: 404")
	void unknownCamera() {
		assertThatThrownBy(() -> this.service.getConfig("cam-99")).isInstanceOf(ApiException.class)
			.extracting((e) -> ((ApiException) e).getErrorCode())
			.isEqualTo(ErrorCode.NOT_FOUND);
	}

}
