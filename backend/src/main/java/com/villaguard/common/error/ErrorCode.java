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
	/** 경로는 있지만 HTTP 메서드가 다름 (#60 리뷰: api-conventions 6.2에 추가 예정) */
	METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식이에요."),
	/** Content-Type이 맞지 않음 (#60 리뷰: api-conventions 6.2에 추가 예정) */
	UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식이에요."),
	/** (워커) 영역이 요청한 카메라 소속이 아님 (contracts 1.3, BE-4) */
	ZONE_CAMERA_MISMATCH(HttpStatus.BAD_REQUEST, "영역이 카메라 소속이 아닙니다"),
	/** (워커) 종료된 이벤트의 등급·종료 시각 변경 (contracts 1.3, BE-4). 문구는 openapi 예시 */
	EVENT_ENDED(HttpStatus.CONFLICT, "종료된 이벤트는 등급이나 종료 시각을 바꿀 수 없습니다"),
	// 업무 규칙 코드 (api-conventions 6.3)
	/** 이미 판정한 이벤트에 다시 판정 (D-06, 재판정 없음) */
	VERDICT_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 판정한 이벤트예요."),
	/** 이미 오탐 신고가 있는 이벤트에 다시 신고 (D-07, 이벤트당 1건, BE-10). 문구는 api-conventions·openapi 예시 */
	REPORT_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 오탐 신고한 이벤트예요."),
	/**
	 * 오탐 신고가 접수된 이벤트에 응답 저장 (D-06, 신고 후 응답 잠금, BE-10).
	 * 잠금은 이벤트 단위라 영역에 세대가 여러 개면 다른 세대가 낸 신고로도 잠긴다 (tables.md 3.10)
	 */
	RESPONSE_LOCKED(HttpStatus.CONFLICT, "오탐 신고가 접수된 이벤트라 응답을 바꿀 수 없어요."),
	/** A06 영역 생성: 같은 zone_id가 이미 있음 (zone_id는 운영자 입력) */
	ZONE_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 있는 영역 ID예요."),
	/** 이미 텔레그램이 연결된 사용자가 연결 시작 (api-conventions 6.3, BE-9). 문구는 openapi 예시 */
	TELEGRAM_ALREADY_LINKED(HttpStatus.CONFLICT, "이미 텔레그램이 연결되어 있어요. 해제 후 다시 연결해 주세요."),
	// 공통 코드 (api-conventions 6.2)
	/** 서버 설정이 없어 지금 쓸 수 없는 기능. 예: 텔레그램 봇 토큰·이름 없음 (api-conventions 6.2, BE-9) */
	SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "지금은 이 기능을 사용할 수 없어요."),
	/**
	 * (워커) 클립 50MB 초과 (contracts 3.3, BE-9). 문구는 openapi 예시.
	 * Spring 7의 HttpStatus 413 이름은 CONTENT_TOO_LARGE라서 코드 이름은 계약대로 PAYLOAD_TOO_LARGE로 직접 둔다
	 */
	PAYLOAD_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "클립은 50MB 이하만 올릴 수 있습니다"),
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
