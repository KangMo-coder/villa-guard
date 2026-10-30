package com.villaguard.security;

import java.time.Instant;

import com.villaguard.config.JwtProperties;
import com.villaguard.user.User;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/**
 * access token 발급 (D-09, api-conventions 3.2).
 * 토큰에는 user_id(sub)·role·token_version이 들어간다.
 */
@Component
public class JwtTokenProvider {

	/** token_version 클레임 이름 */
	public static final String CLAIM_TOKEN_VERSION = "token_version";

	/** role 클레임 이름 (참고용. 권한 판단은 요청마다 DB의 role로 한다) */
	public static final String CLAIM_ROLE = "role";

	private final JwtEncoder jwtEncoder;

	private final JwtProperties properties;

	public JwtTokenProvider(JwtEncoder jwtEncoder, JwtProperties properties) {
		this.jwtEncoder = jwtEncoder;
		this.properties = properties;
	}

	public String issue(User user) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.subject(String.valueOf(user.getId()))
			.issuedAt(now)
			.expiresAt(now.plus(this.properties.expiresIn()))
			.claim(CLAIM_ROLE, user.getRole().name())
			.claim(CLAIM_TOKEN_VERSION, user.getTokenVersion())
			.build();
		JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
		return this.jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
	}

	/** 응답의 expires_in(초) */
	public long expiresInSeconds() {
		return this.properties.expiresIn().toSeconds();
	}

}
