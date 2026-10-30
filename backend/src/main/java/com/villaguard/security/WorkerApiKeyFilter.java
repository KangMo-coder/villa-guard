package com.villaguard.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * AI 워커 API의 X-Worker-Key 확인 (contracts 1.1).
 * 키가 맞으면 ROLE_WORKER로 인증하고, 없거나 틀리면 인증하지 않은 채로 넘긴다.
 * 인증되지 않은 요청은 워커 보안 체인이 401 UNAUTHORIZED로 응답한다.
 *
 * 워커 체인에만 붙여야 하므로 @Component로 등록하지 않는다(서블릿 필터로 전체 요청에 걸리는 것 방지).
 */
public class WorkerApiKeyFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Worker-Key";

	public static final String ROLE_WORKER = "ROLE_WORKER";

	private final byte[] expectedKey;

	private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

	public WorkerApiKeyFilter(String apiKey) {
		this.expectedKey = apiKey.getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String provided = request.getHeader(HEADER);
		if (provided != null && matches(provided)) {
			SecurityContext context = this.contextHolder.createEmptyContext();
			context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("ai-worker", null,
					List.of(new SimpleGrantedAuthority(ROLE_WORKER))));
			this.contextHolder.setContext(context);
		}
		chain.doFilter(request, response);
	}

	/** 비교 시간으로 키를 추측할 수 없게 상수 시간 비교 */
	private boolean matches(String provided) {
		return MessageDigest.isEqual(this.expectedKey, provided.getBytes(StandardCharsets.UTF_8));
	}

}
