package com.villaguard.notification;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;

/**
 * 등급·행동 표시명 (화면 명세 v0.8 8.3). 주민 웹(FE labels.js)과 같은 이름을 쓴다. 모르는 값은 "확인 중".
 */
public final class DisplayNames {

	static final String UNKNOWN = "확인 중";

	private DisplayNames() {
	}

	public static String level(EventLevel level) {
		if (level == null) {
			return UNKNOWN;
		}
		return switch (level) {
			case CAUTION -> "주의";
			case SUSPECT -> "침입 의심";
		};
	}

	public static String action(EventAction action) {
		if (action == null) {
			return UNKNOWN;
		}
		return switch (action) {
			case INTRUSION_ATTEMPT -> "침입 시도";
			case DOOR_TAMPERING -> "문 열기 반복 시도";
			case REPEATED_KNOCKING -> "반복 두드림";
			case LOITERING -> "문 앞 서성거림";
			case WALL_CLIMBING -> "월담";
		};
	}

}
