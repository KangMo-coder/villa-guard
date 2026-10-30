package com.villaguard.auth;

import java.util.Optional;

import com.villaguard.auth.dto.LoginRequest;
import com.villaguard.auth.dto.LoginResponse;
import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.security.JwtTokenProvider;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 로그인 (D-09). 계정은 운영자가 발급하며 회원가입 API는 없다.
 */
@Service
public class AuthService {

	private final UserRepository userRepository;

	private final PasswordEncoder passwordEncoder;

	private final JwtTokenProvider tokenProvider;

	/**
	 * 없는 아이디일 때도 BCrypt 비교를 한 번 해서 응답 시간 차이로 아이디 존재 여부가 드러나지 않게 한다.
	 * 실제 로그인에 쓰이지 않는 임의 값의 해시.
	 */
	private final String dummyHash;

	public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder,
			JwtTokenProvider tokenProvider) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.tokenProvider = tokenProvider;
		this.dummyHash = passwordEncoder.encode("villa-guard-dummy-password-for-timing");
	}

	/**
	 * 아이디나 비밀번호가 틀리면 어느 쪽이 틀렸는지 알리지 않고 401 LOGIN_FAILED (api-conventions 3.1).
	 */
	public LoginResponse login(LoginRequest request) {
		Optional<User> found = this.userRepository.findByLoginId(request.loginId());
		String hash = found.map(User::getPasswordHash).orElse(this.dummyHash);
		boolean passwordMatches = this.passwordEncoder.matches(request.password(), hash);
		if (found.isEmpty() || !passwordMatches) {
			throw new ApiException(ErrorCode.LOGIN_FAILED);
		}
		User user = found.get();
		String token = this.tokenProvider.issue(user);
		return LoginResponse.bearer(token, this.tokenProvider.expiresInSeconds(),
				new LoginResponse.LoginUser(user.getId(), user.getRole(), user.getUnitId()));
	}

}
