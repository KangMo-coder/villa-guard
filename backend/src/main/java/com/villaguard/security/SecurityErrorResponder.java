package com.villaguard.security;

import java.io.IOException;

import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.error.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * Spring Security 단계의 401·403을 공통 오류 형식 {code, message}로 응답한다 (api-conventions 6장).
 *
 * 로그인 페이지로 리다이렉트하지 않고 항상 JSON만 준다. 텔레그램 알림 링크로 들어온 미로그인 사용자는
 * FE가 401을 받고 로그인 화면으로 보낸 뒤, 로그인에 성공하면 원래 이벤트 화면으로 돌려보낸다.
 * 서버는 세션·쿠키 없이 토큰만 보므로 돌아갈 경로를 서버에 저장하지 않는다(D-09).
 */
public class SecurityErrorResponder implements AuthenticationEntryPoint, AccessDeniedHandler {

	private final ObjectMapper objectMapper;

	private final ErrorResponse unauthorizedBody;

	public SecurityErrorResponder(ObjectMapper objectMapper, ErrorResponse unauthorizedBody) {
		this.objectMapper = objectMapper;
		this.unauthorizedBody = unauthorizedBody;
	}

	/** 주민·운영자 API용: 토큰 없음·만료·token_version 불일치 → 401 UNAUTHORIZED "다시 로그인해 주세요." */
	public static SecurityErrorResponder forUserApi(ObjectMapper objectMapper) {
		return new SecurityErrorResponder(objectMapper, ErrorResponse.of(ErrorCode.UNAUTHORIZED));
	}

	/** 워커 API용: 키 없음·불일치 → 401 UNAUTHORIZED (openapi WorkerUnauthorized 문구) */
	public static SecurityErrorResponder forWorkerApi(ObjectMapper objectMapper) {
		return new SecurityErrorResponder(objectMapper,
				ErrorResponse.of(ErrorCode.UNAUTHORIZED, "워커 키가 올바르지 않습니다"));
	}

	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException authException) throws IOException {
		write(response, HttpServletResponse.SC_UNAUTHORIZED, this.unauthorizedBody);
	}

	/** 역할 권한 없음 → 403 FORBIDDEN */
	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response,
			AccessDeniedException accessDeniedException) throws IOException {
		write(response, HttpServletResponse.SC_FORBIDDEN, ErrorResponse.of(ErrorCode.FORBIDDEN));
	}

	private void write(HttpServletResponse response, int status, ErrorResponse body) throws IOException {
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		this.objectMapper.writeValue(response.getOutputStream(), body);
	}

}
