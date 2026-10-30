package com.villaguard.common.error;

import org.springframework.http.HttpStatus;

/**
 * API 오류 코드 (api-conventions 6장, contracts 1.3).
 * FE는 code로 분기하고 message는 그대로 보여 주거나 참고만 한다.
 * 업무 규칙 코드(6.3)는 각 기능 담당이 구현하면서 추가한다.
 */
public enum ErrorCode {

	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "입력값을 확인해 주세요."),
	UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요."),
	LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "아이디 또는 비밀번호를 확인해 주세요."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없어요."),
	NOT_FOUND(HttpStatus.NOT_FOUND, "대상을 찾을 수 없어요."),
	// PAYLOAD_TOO_LARGE(413)는 클립 업로드(BE-9)에서 contracts 문구와 함께 추가
	// INTERNAL_ERROR 문구는 명세에 정해진 예시가 없어 임시 문구 (PR에서 확인 요청)
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했어요. 잠시 후 다시 시도해 주세요.");

	private final HttpStatus status;

	private final String defaultMessage;

	ErrorCode(HttpStatus status, String defaultMessage) {
		this.status = status;
		this.defaultMessage = defaultMessage;
	}

	public HttpStatus status() {
		return this.status;
	}

	public String defaultMessage() {
		return this.defaultMessage;
	}

}
