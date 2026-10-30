package com.villaguard.security;

import com.villaguard.user.User;
import com.villaguard.user.UserRepository;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

/**
 * 서명·만료 검증을 통과한 JWT를 AuthUserAuthentication으로 바꾼다.
 *
 * 요청마다 DB의 사용자를 다시 읽어서
 * - 사용자가 없으면 401
 * - 토큰의 token_version이 DB 값과 다르면 401 (D-09 강제 만료)
 * - 역할·세대는 토큰이 아니라 DB 값을 쓴다 (발급 뒤에 바뀌어도 바로 반영)
 *
 * 여기서 던진 InvalidBearerTokenException은 Spring Security가 401(UNAUTHORIZED)로 응답한다.
 * Converter 빈으로 등록하면 MVC 변환기로도 잡히므로 SecurityConfig에서 직접 만든다.
 */
public class TokenVersionJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

	private final UserRepository userRepository;

	public TokenVersionJwtAuthenticationConverter(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	@Override
	public AbstractAuthenticationToken convert(Jwt jwt) {
		Long userId = parseUserId(jwt.getSubject());
		Object tokenVersion = jwt.getClaim(JwtTokenProvider.CLAIM_TOKEN_VERSION);
		if (!(tokenVersion instanceof Number version)) {
			throw new InvalidBearerTokenException("token_version이 없는 토큰");
		}
		User user = this.userRepository.findById(userId)
			.orElseThrow(() -> new InvalidBearerTokenException("없는 사용자"));
		if (user.getTokenVersion() != version.longValue()) {
			throw new InvalidBearerTokenException("만료된 토큰(token_version 불일치)");
		}
		AuthUser principal = new AuthUser(user.getId(), user.getRole(), user.getUnitId());
		return new AuthUserAuthentication(principal, jwt);
	}

	private static Long parseUserId(String subject) {
		try {
			return Long.valueOf(subject);
		}
		catch (NumberFormatException | NullPointerException e) {
			throw new InvalidBearerTokenException("sub가 사용자 id가 아님");
		}
	}

}
