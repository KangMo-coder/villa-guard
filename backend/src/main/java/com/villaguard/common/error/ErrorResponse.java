package com.villaguard.common.error;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 오류 응답 본문 {code, message, errors?} (api-conventions 6.1).
 * errors는 400 INVALID_REQUEST에서 어떤 칸이 틀렸는지 알려 줄 때만 붙는다.
 */
public record ErrorResponse(String code, String message,
		@JsonInclude(JsonInclude.Include.NON_NULL) List<FieldError> errors) {

	public static ErrorResponse of(ErrorCode errorCode) {
		return new ErrorResponse(errorCode.name(), errorCode.defaultMessage(), null);
	}

	public static ErrorResponse of(ErrorCode errorCode, String message) {
		return new ErrorResponse(errorCode.name(), message, null);
	}

	public static ErrorResponse invalid(List<FieldError> errors) {
		return new ErrorResponse(ErrorCode.INVALID_REQUEST.name(), ErrorCode.INVALID_REQUEST.defaultMessage(),
				errors);
	}

	/** 입력 오류 항목. field는 API 필드 이름(snake_case) */
	public record FieldError(String field, String reason) {
	}

}
