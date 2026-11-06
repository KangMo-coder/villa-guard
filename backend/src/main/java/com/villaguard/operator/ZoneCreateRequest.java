package com.villaguard.operator;

import java.util.List;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * POST /api/operator/zones 감시영역 생성 (A06).
 *
 * @param zoneId 운영자가 입력하는 영역 id. 워커 이벤트·로컬 설정이 이 id로 영역을 가리키므로 만든 뒤에는 바꾸지 않는다
 * @param cameraId 영역이 속한 카메라. 만든 뒤에는 바꾸지 않는다
 * @param unitIds 대상 세대. 세대 전용은 1개 이상(다중 선택), 공용은 빈 배열(또는 생략)
 */
public record ZoneCreateRequest(
		@NotBlank(message = "영역 ID를 입력해 주세요.") @Size(max = 64, message = "64자 이하여야 해요.")
		@Pattern(regexp = ZoneRules.ZONE_ID_PATTERN,
				message = "영문 소문자·숫자를 '-'로 이어 주세요. 예: zone-201-door") String zoneId,
		@NotBlank(message = "카메라를 선택해 주세요.") String cameraId,
		@NotBlank(message = "위치 이름을 입력해 주세요.") @Size(max = 100, message = "100자 이하여야 해요.") String name,
		@NotNull(message = "영역 유형을 선택해 주세요.") ZoneType type,
		@NotNull(message = "감시영역을 지정해 주세요.") @Valid RectDto rect,
		@Valid PointDto doorLockPoint,
		List<Long> unitIds) implements ZoneFields {

}
