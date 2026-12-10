package com.villaguard.telegram;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 로그에 쓸 지난 시간 글자 ("1분 32초", "2분", "40초"). 텔레그램 polling·발송 작업자의 장애 시간 로그가 같이 쓴다.
 */
public final class DurationText {

	private DurationText() {
	}

	/** 초 단위까지만 쓴다. 음수는 0초로 */
	public static String of(Duration duration) {
		long seconds = Math.max(duration.toSeconds(), 0);
		long hours = seconds / 3600;
		long minutes = (seconds % 3600) / 60;
		long rest = seconds % 60;
		List<String> parts = new ArrayList<>();
		if (hours > 0) {
			parts.add(hours + "시간");
		}
		if (minutes > 0) {
			parts.add(minutes + "분");
		}
		if (rest > 0 || parts.isEmpty()) {
			parts.add(rest + "초");
		}
		return String.join(" ", parts);
	}

}
