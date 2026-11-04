package com.villaguard.operator;

import com.villaguard.event.VerdictType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 판정 저장 요청 (openapi VerdictRequest, D-06).
 * verdict 값이 enum이 아니면 JSON 변환 단계에서 400 INVALID_REQUEST.
 *
 * @param note 판정 근거. 필수이며 비었거나 공백만 있으면 400 (errors[].field = note).
 *             DB도 공백만 있는 근거를 막는다(ck_operator_verdict_note)
 */
public record VerdictRequest(@NotNull(message = "판정을 선택해 주세요.") VerdictType verdict,
		@NotBlank(message = "판정 근거를 입력해 주세요.") String note) {

}
