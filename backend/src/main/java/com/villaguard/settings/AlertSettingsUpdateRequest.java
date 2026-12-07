package com.villaguard.settings;

import jakarta.validation.constraints.NotNull;

/**
 * U07 주의 알림 설정 변경 요청 (openapi AlertSettingsUpdate).
 * 신고 요청의 training_consent처럼 Boolean으로 받는다. 필드가 없거나 null이면 @NotNull로 400 + errors,
 * boolean으로 읽을 수 없는 값이면 JSON 변환 단계에서 400(errors 없음).
 *
 * @param cautionAlertEnabled 주의 알림 수신 여부. 필수
 */
public record AlertSettingsUpdateRequest(
		@NotNull(message = "주의 알림 수신 여부를 선택해 주세요.") Boolean cautionAlertEnabled) {

}
