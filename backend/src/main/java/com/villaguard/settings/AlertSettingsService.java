package com.villaguard.settings;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.user.User;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * U07 주의 알림 설정 (D-10). 사용자 단위 값(users.caution_alert_enabled)이라 세대는 확인하지 않는다.
 * 주민은 DB CHECK(ck_users_role_unit)로 세대가 항상 있고, 역할은 SecurityConfig가 /api/me/**에서 확인한다.
 * 바꾼 값은 다음 CAUTION 이벤트부터 알림 대상 결정(NotificationRepository.findResidentRecipients)에 쓰인다.
 */
@Service
public class AlertSettingsService {

	private final SettingsUserLockRepository userRepository;

	public AlertSettingsService(SettingsUserLockRepository userRepository) {
		this.userRepository = userRepository;
	}

	@Transactional(readOnly = true)
	public AlertSettings get(Long userId) {
		return AlertSettings.from(findUser(userId, false));
	}

	/**
	 * 사용자 행을 잠근 뒤 바꾼다(SettingsUserLockRepository 설명). 같은 값이면 UPDATE 없이 그대로 돌려준다.
	 * READ COMMITTED: 잠금을 기다린 뒤 다른 요청이 커밋한 값을 읽는다(텔레그램 연결 처리와 같음).
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public AlertSettings update(Long userId, boolean enabled) {
		User user = findUser(userId, true);
		user.changeCautionAlertEnabled(enabled);
		return AlertSettings.from(user);
	}

	private User findUser(Long userId, boolean forUpdate) {
		return (forUpdate ? this.userRepository.findByIdForUpdate(userId) : this.userRepository.findById(userId))
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

}
