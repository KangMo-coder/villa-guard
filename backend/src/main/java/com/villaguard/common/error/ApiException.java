package com.villaguard.common.error;

/**
 * 업무 로직에서 정해진 오류 코드로 응답할 때 던지는 예외.
 * GlobalExceptionHandler가 {code, message} 형식으로 바꿔 응답한다.
 */
public class ApiException extends RuntimeException {

	private final ErrorCode errorCode;

	public ApiException(ErrorCode errorCode) {
		this(errorCode, errorCode.defaultMessage());
	}

	public ApiException(ErrorCode errorCode, String message) {
		super(message);
		this.errorCode = errorCode;
	}

	public ErrorCode getErrorCode() {
		return this.errorCode;
	}

}
