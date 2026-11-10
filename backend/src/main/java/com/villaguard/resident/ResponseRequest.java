package com.villaguard.resident;

import com.villaguard.event.ResponseType;
import jakarta.validation.constraints.NotNull;

/**
 * U04 응답 저장 요청 (openapi ResponseRequest).
 * 값이 enum이 아니면 JSON 변환 단계에서 400. NORMAL은 오탐 신고(/report)로만 받으므로 서비스에서 400으로 막는다.
 *
 * @param response SUSPICIOUS(실제 의심 상황이에요) 또는 UNSURE(잘 모르겠어요)
 */
public record ResponseRequest(@NotNull(message = "응답을 선택해 주세요.") ResponseType response) {

}
