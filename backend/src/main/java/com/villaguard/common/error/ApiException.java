package com.villaguard.common.error;

import java.util.List;

/**
 * 업무 로직에서 정해진 오류 코드로 응답할 때 던지는 예외.
 * GlobalExceptionHandler가 {code, message, errors?} 형식으로 바꿔 응답한다.
 * errors는 {@link #invalid}로 만든 400 INVALID_REQUEST에만 붙는다.
 */
public class ApiException extends RuntimeException {

	private final ErrorCode errorCode;

	/** 칸별 오류. {@link #invalid}로 만들 때만 값이 있고, 없으면 null → 응답에 errors를 넣지 않음 */
	private final List<ErrorResponse.FieldError> errors;

	public ApiException(ErrorCode errorCode) {
		this(errorCode, errorCode.defaultMessage());
	}

	public ApiException(ErrorCode errorCode, String message) {
		super(message);
		this.errorCode = errorCode;
		this.errors = null;
	}

	private ApiException(List<ErrorResponse.FieldError> errors) {
		super(ErrorCode.INVALID_REQUEST.defaultMessage());
		this.errorCode = ErrorCode.INVALID_REQUEST;
		this.errors = (errors == null || errors.isEmpty()) ? null : List.copyOf(errors);
	}

	/**
	 * 400 INVALID_REQUEST + 칸별 errors (BE-4). @Valid 실패와 같은 모양으로 응답한다.
	 * 필드끼리·저장된 값과 비교하는 규칙처럼 Bean Validation으로 못 거는 입력 오류에 쓴다
	 * (예: action만 옴, ended_at이 started_at보다 앞섬). field는 API 필드 이름(snake_case). 빈 목록이면 errors 없음
	 */
	public static ApiException invalid(List<ErrorResponse.FieldError> errors) {
		return new ApiException(errors);
	}

	/** 400 INVALID_REQUEST + 칸 하나 (BE-8: 없는 카메라·세대처럼 DB를 봐야 아는 입력 오류) */
	public static ApiException invalid(String field, String reason) {
		return invalid(List.of(new ErrorResponse.FieldError(field, reason)));
	}

	public ErrorCode getErrorCode() {
		return this.errorCode;
	}

	public List<ErrorResponse.FieldError> getErrors() {
		return this.errors;
	}

}
