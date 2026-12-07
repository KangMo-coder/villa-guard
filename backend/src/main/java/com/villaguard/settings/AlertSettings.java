package com.villaguard.settings;

import com.villaguard.user.User;

/**
 * U07 주의 알림 설정 응답 (openapi AlertSettings). GET·PATCH /api/me/settings가 같은 모양을 돌려준다.
 *
 * @param cautionAlertEnabled 주의(CAUTION) 이벤트 알림 수신 여부. 기본 꺼짐 (D-10, tables.md 3.3)
 */
public record AlertSettings(boolean cautionAlertEnabled) {

	static AlertSettings from(User user) {
		return new AlertSettings(user.isCautionAlertEnabled());
	}

}
