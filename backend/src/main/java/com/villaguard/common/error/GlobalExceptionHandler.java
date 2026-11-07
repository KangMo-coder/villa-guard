package com.villaguard.common.error;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 컨트롤러에서 난 예외를 {code, message, errors?} 형식으로 바꾼다 (api-conventions 6장).
 * 인증(401)·권한(403) 오류는 컨트롤러에 오기 전에 Spring Security가 처리하므로
 * security.SecurityErrorResponder에서 같은 형식으로 응답한다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ErrorResponse> handleApi(ApiException e) {
		ErrorCode code = e.getErrorCode();
		if (e.getErrors() != null) {
			// ApiException.invalid(): @Valid 실패와 같은 모양 (입력값을 확인해 주세요. + errors)
			return ResponseEntity.status(code.status()).body(ErrorResponse.invalid(e.getErrors()));
		}
		return ResponseEntity.status(code.status()).body(ErrorResponse.of(code, e.getMessage()));
	}

	/** @Valid 검증 실패 → 400 INVALID_REQUEST + 칸별 errors */
	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException e) {
		List<ErrorResponse.FieldError> errors = e.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(fe -> new ErrorResponse.FieldError(toSnakeCase(fe.getField()), fe.getDefaultMessage()))
			.toList();
		return ResponseEntity.badRequest().body(ErrorResponse.invalid(errors));
	}

	/** JSON 형식 오류, 타입 불일치(enum 값 오류 등), 경로·쿼리 값 타입 오류 → 400 INVALID_REQUEST */
	@ExceptionHandler({ HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class })
	public ResponseEntity<ErrorResponse> handleBadInput(Exception e) {
		return ResponseEntity.badRequest().body(ErrorResponse.of(ErrorCode.INVALID_REQUEST));
	}

	/**
	 * 업로드 크기 초과(multipart 설정: 파일 50MB·요청 55MB) → 413 PAYLOAD_TOO_LARGE (contracts 3.3, BE-9).
	 * 지금 파일 업로드는 클립뿐이라 클립 문구를 쓴다. 컨트롤러에 가기 전(요청을 읽을 때) 나는 예외라 여기서 처리한다.
	 */
	@ExceptionHandler(MaxUploadSizeExceededException.class)
	public ResponseEntity<ErrorResponse> handleTooLarge(MaxUploadSizeExceededException e) {
		return ResponseEntity.status(ErrorCode.PAYLOAD_TOO_LARGE.status())
			.body(ErrorResponse.of(ErrorCode.PAYLOAD_TOO_LARGE));
	}

	/** multipart 본문이 깨짐(경계 문자열 오류 등) → 400 INVALID_REQUEST. 그대로 두면 500이 됨 */
	@ExceptionHandler(MultipartException.class)
	public ResponseEntity<ErrorResponse> handleBadMultipart(MultipartException e) {
		return ResponseEntity.badRequest().body(ErrorResponse.of(ErrorCode.INVALID_REQUEST));
	}

	/** 없는 경로 → 404 NOT_FOUND */
	@ExceptionHandler(NoResourceFoundException.class)
	public ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException e) {
		return ResponseEntity.status(ErrorCode.NOT_FOUND.status()).body(ErrorResponse.of(ErrorCode.NOT_FOUND));
	}

	/**
	 * 그 밖의 예외.
	 * - Spring MVC 표준 오류는 상태 코드를 그대로 둔다. 405·415는 고정 한국어 문구(#60 리뷰),
	 *   그 밖에 공통 코드 표(6.2)에 없는 4xx는 HTTP 상태 이름을 code로 쓴다.
	 * - 예상하지 못한 오류는 500. 응답에는 내부 내용(예외 이름, 스택)을 넣지 않고 로그로만 남긴다.
	 */
	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorResponse> handleOthers(Exception e) {
		if (e instanceof org.springframework.web.ErrorResponse springError) {
			HttpStatusCode status = springError.getStatusCode();
			ErrorCode known = switch (status.value()) {
				case 400 -> ErrorCode.INVALID_REQUEST;
				case 404 -> ErrorCode.NOT_FOUND;
				case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
				case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
				default -> null;
			};
			if (known != null) {
				return ResponseEntity.status(known.status()).body(ErrorResponse.of(known));
			}
			if (status.is4xxClientError()) {
				HttpStatus resolved = HttpStatus.resolve(status.value());
				String code = (resolved != null) ? resolved.name() : "HTTP_" + status.value();
				String detail = springError.getBody().getDetail();
				return ResponseEntity.status(status)
					.body(new ErrorResponse(code, (detail != null) ? detail : code, null));
			}
		}
		log.error("처리하지 못한 예외", e);
		return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.status())
			.body(ErrorResponse.of(ErrorCode.INTERNAL_ERROR));
	}

	/** loginId → login_id (API 필드 이름과 맞춤) */
	static String toSnakeCase(String field) {
		return field.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase();
	}

}
