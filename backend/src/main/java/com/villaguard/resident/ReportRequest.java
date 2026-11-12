package com.villaguard.resident;

import com.villaguard.event.ReportReason;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * U05 오탐 신고 요청 (openapi ReportRequest, D-06, D-11).
 * reason 값이 enum이 아니면 JSON 변환 단계에서 400.
 *
 * @param detail 추가 설명(선택). 1000자 이하. 앞뒤 공백을 정리하고 비면 저장하지 않는다(null)
 * @param trainingConsent 학습 활용 동의. 필수(true/false 중 하나를 고르게 함)
 */
public record ReportRequest(@NotNull(message = "신고 사유를 선택해 주세요.") ReportReason reason,
		@Size(max = ReportRequest.DETAIL_MAX, message = "추가 설명은 1000자 이하로 입력해 주세요.") String detail,
		@NotNull(message = "학습 활용 동의 여부를 선택해 주세요.") Boolean trainingConsent) {

	/** openapi ReportRequest.detail maxLength */
	public static final int DETAIL_MAX = 1000;

	/** 저장할 추가 설명. 앞뒤 공백을 지우고 비면 null */
	String normalizedDetail() {
		if (this.detail == null) {
			return null;
		}
		String stripped = this.detail.strip();
		return stripped.isEmpty() ? null : stripped;
	}

}
