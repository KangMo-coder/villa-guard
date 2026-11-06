package com.villaguard.operator;

import java.util.List;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * PUT /api/operator/zones/{zone_id} 감시영역 수정 (A06). 칸 전체를 보내고 통째로 바꾼다.
 * 영역 id와 카메라는 바꿀 수 없다. 도어락 위치를 지우려면 door_lock_point를 null로 보낸다(공용 영역만, 화면의 '초기화').
 */
public record ZoneUpdateRequest(
		@NotBlank(message = "위치 이름을 입력해 주세요.") @Size(max = 100, message = "100자 이하여야 해요.") String name,
		@NotNull(message = "영역 유형을 선택해 주세요.") ZoneType type,
		@NotNull(message = "감시영역을 지정해 주세요.") @Valid RectDto rect,
		@Valid PointDto doorLockPoint,
		List<Long> unitIds) implements ZoneFields {

}
