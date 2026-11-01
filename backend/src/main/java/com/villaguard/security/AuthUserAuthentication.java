package com.villaguard.security;

import java.util.List;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * JWT 검증과 token_version 확인을 통과한 요청의 인증 정보.
 * principal은 AuthUser, 권한은 ROLE_RESIDENT 또는 ROLE_OPERATOR 하나.
 */
public class AuthUserAuthentication extends AbstractAuthenticationToken {

	private final AuthUser principal;

	private final Jwt jwt;

	public AuthUserAuthentication(AuthUser principal, Jwt jwt) {
		super(List.of(new SimpleGrantedAuthority(principal.role().authority())));
		this.principal = principal;
		this.jwt = jwt;
		setAuthenticated(true);
	}

	@Override
	public AuthUser getPrincipal() {
		return this.principal;
	}

	@Override
	public Object getCredentials() {
		return this.jwt.getTokenValue();
	}

	@Override
	public String getName() {
		return String.valueOf(this.principal.userId());
	}

}
