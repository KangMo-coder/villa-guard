package com.villaguard.security;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import com.villaguard.config.WorkerProperties;
import com.villaguard.user.Role;
import com.villaguard.user.UserRepository;
import tools.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * 인증·권한 규칙 (BE-3, api-conventions 2·3장, contracts 1.1).
 *
 * 워커 API와 주민·운영자 API는 경로가 겹치는 곳이 있어서(POST /api/events와 GET /api/events/{id} 등)
 * 경로가 아니라 "메서드 + 경로" 단위로 보안 체인을 나눈다.
 * 1) 워커 체인: contracts 3장의 워커 API 6개. X-Worker-Key만 인정하고 JWT는 보지 않는다.
 * 2) 주민·운영자 체인: 그 밖의 모든 요청. JWT(Bearer)만 인정하고 워커 키는 보지 않는다.
 * 그래서 워커 키로 주민·운영자 API를, JWT로 워커 API를 호출하면 401이 된다.
 *
 * 세션·쿠키·CSRF는 쓰지 않는다. 토큰은 응답 본문으로 주고 FE가 Authorization 헤더로 보낸다(D-09).
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

	/** 워커 전용 API (contracts 3장). 스냅샷 PUT(3.6)은 Should지만 계약에 있어 미리 포함 */
	static final RequestMatcher WORKER_API = new OrRequestMatcher(
			pathPattern(HttpMethod.POST, "/api/events"),
			pathPattern(HttpMethod.PATCH, "/api/events/{eventId}"),
			pathPattern(HttpMethod.POST, "/api/events/{eventId}/clip"),
			pathPattern(HttpMethod.GET, "/api/cameras/{cameraId}/config"),
			pathPattern(HttpMethod.POST, "/api/cameras/{cameraId}/heartbeat"),
			pathPattern(HttpMethod.PUT, "/api/cameras/{cameraId}/snapshot"));

	/** 인증 없이 여는 주민·운영자 쪽 경로. 여기서는 Authorization 헤더가 있어도 무시한다 */
	static final RequestMatcher PUBLIC_API = new OrRequestMatcher(
			pathPattern(HttpMethod.POST, "/api/auth/login"),
			pathPattern(HttpMethod.GET, "/health"),
			// 클립 재생: <video src>는 헤더를 못 붙여서 JWT 대신 서명 쿼리로 확인 (clip.ClipPlaybackService)
			pathPattern(HttpMethod.GET, "/api/clips/{eventId}"),
			pathPattern("/error"));

	/** Swagger UI (로컬 프로필에서만 켜짐) */
	static final RequestMatcher SWAGGER = new OrRequestMatcher(
			pathPattern("/swagger-ui.html"),
			pathPattern("/swagger-ui/**"),
			pathPattern("/v3/api-docs/**"),
			pathPattern("/openapi.yaml"));

	@Bean
	@Order(1)
	SecurityFilterChain workerApiChain(HttpSecurity http, WorkerProperties workerProperties,
			ObjectMapper objectMapper) throws Exception {
		SecurityErrorResponder responder = SecurityErrorResponder.forWorkerApi(objectMapper);
		http.securityMatcher(WORKER_API);
		disableBrowserFeatures(http);
		http.addFilterBefore(new WorkerApiKeyFilter(workerProperties.apiKey()), AnonymousAuthenticationFilter.class)
			.exceptionHandling((e) -> e.authenticationEntryPoint(responder).accessDeniedHandler(responder))
			.authorizeHttpRequests((auth) -> auth.anyRequest().hasAuthority(WorkerApiKeyFilter.ROLE_WORKER));
		return http.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain userApiChain(HttpSecurity http, UserRepository userRepository, ObjectMapper objectMapper,
			@Value("${springdoc.swagger-ui.enabled:false}") boolean swaggerEnabled) throws Exception {
		SecurityErrorResponder responder = SecurityErrorResponder.forUserApi(objectMapper);
		String resident = Role.RESIDENT.name();
		String operator = Role.OPERATOR.name();
		disableBrowserFeatures(http);
		http.authorizeHttpRequests((auth) -> {
			auth.requestMatchers(PUBLIC_API).permitAll();
			if (swaggerEnabled) {
				auth.requestMatchers(SWAGGER).permitAll();
			}
			else {
				// 배포(Swagger 꺼짐)에서는 jar에 들어 있는 openapi.yaml도 로그인 사용자에게 내주지 않음 (#60 리뷰)
				auth.requestMatchers(SWAGGER).denyAll();
			}
			auth
				// 내 정보는 주민·운영자 모두. 그 아래 /api/me/** 는 주민 전용 (api-conventions 2장)
				.requestMatchers(HttpMethod.GET, "/api/me").hasAnyRole(resident, operator)
				.requestMatchers("/api/me/**").hasRole(resident)
				// 이벤트에 대한 주민 행동(응답·오탐 신고)은 주민만. 운영자가 호출하면 403
				.requestMatchers(HttpMethod.POST, "/api/events/{eventId}/response", "/api/events/{eventId}/report")
				.hasRole(resident)
				.requestMatchers("/api/operator/**").hasRole(operator)
				// 이벤트 상세 등 공용 API는 로그인만 확인하고, 세대 권한은 각 기능에서 확인 (BE-10 ResidentEventAccess)
				.anyRequest()
				.authenticated();
		})
			.oauth2ResourceServer((oauth2) -> oauth2.bearerTokenResolver(bearerTokenResolver())
				.jwt((jwt) -> jwt.jwtAuthenticationConverter(new TokenVersionJwtAuthenticationConverter(userRepository)))
				.authenticationEntryPoint(responder)
				.accessDeniedHandler(responder))
			.exceptionHandling((e) -> e.authenticationEntryPoint(responder).accessDeniedHandler(responder));
		return http.build();
	}

	/**
	 * 공개 경로에서는 Authorization 헤더를 읽지 않는다.
	 * 예: FE에 만료된 토큰이 남아 있는 채로 로그인을 다시 시도해도 401이 아니라 로그인이 처리됨.
	 */
	private static BearerTokenResolver bearerTokenResolver() {
		DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
		return (request) -> PUBLIC_API.matches(request) ? null : delegate.resolve(request);
	}

	/** API 서버라 브라우저용 기능(세션, CSRF, 폼 로그인, Basic 인증, 로그아웃, 요청 캐시)은 끈다 */
	private static void disableBrowserFeatures(HttpSecurity http) throws Exception {
		http.csrf(AbstractHttpConfigurer::disable)
			.sessionManagement((s) -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.formLogin(AbstractHttpConfigurer::disable)
			.httpBasic(AbstractHttpConfigurer::disable)
			.logout(AbstractHttpConfigurer::disable)
			.requestCache(AbstractHttpConfigurer::disable);
	}

}
