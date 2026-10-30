package com.villaguard.user;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.security.AuthUser;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/me: 로그인한 사용자의 계정·역할·세대 (U01·A01·U07). 주민·운영자 모두 사용.
 */
@RestController
public class MeController {

	private final UserRepository userRepository;

	public MeController(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	@GetMapping("/api/me")
	public MeResponse me(@AuthenticationPrincipal AuthUser authUser) {
		User user = this.userRepository.findWithUnitById(authUser.userId())
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		return MeResponse.from(user);
	}

}
