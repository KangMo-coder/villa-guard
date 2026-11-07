package com.villaguard.notification;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;

/**
 * 주민 침입 알림 문구 (D-05, D-10 v2.13, 화면 명세 8.3, contracts 5장). parse_mode 없는 일반 텍스트.
 * <pre>
 * 침입 의심 감지
 * 23시 41분 감지 (3분 전)
 * 행동: 문 열기 반복 시도        ← SUSPECT + 침입 시도면 생략('침입 의심'과 겹침)
 * 위치: 201호 현관
 * 확인하기: {FRONT_URL}/events/{event_id}
 * </pre>
 * <ul>
 * <li>경과 = 보내기 직전 시각 − started_at. 재시도 때도 보내는 시각으로 다시 계산한다</li>
 * <li>1분 미만이거나 started_at이 보내는 시각보다 미래(워커 PC·서버 시계 어긋남)면 경과를 뺀다</li>
 * <li>분은 버림. 60분 이상은 "1시간 20분 전", 24시간이 넘어도 시간으로 센다("26시간 10분 전")</li>
 * <li>감지 날짜가 보내는 날과 다르면 날짜를, 연도가 다르면 연도도 붙인다. 시각은 모두 KST</li>
 * </ul>
 */
public class NotificationMessageFormatter {

	/** SUSPECT 알림 제목 (D-05) */
	static final String SUSPECT_TITLE = "침입 의심 감지";

	/** CAUTION 알림 제목 (화면 명세 8.3) */
	static final String CAUTION_TITLE = "주의 상황 감지";

	private final String frontUrl;

	/** @param frontUrl 주민 웹 주소, 끝의 / 없이 (TelegramProperties.frontUrl) */
	public NotificationMessageFormatter(String frontUrl) {
		this.frontUrl = frontUrl;
	}

	/**
	 * @param item 발송 직전 확인을 마친 알림
	 * @param sendAt 보내기 직전 시각 (KST)
	 */
	public String format(DispatchItem item, LocalDateTime sendAt) {
		List<String> lines = new ArrayList<>();
		lines.add(title(item.level()));
		lines.add(detectedAt(item.startedAt(), sendAt));
		if (!(item.level() == EventLevel.SUSPECT && item.action() == EventAction.INTRUSION_ATTEMPT)) {
			lines.add("행동: " + DisplayNames.action(item.action()));
		}
		lines.add("위치: " + item.zoneName());
		lines.add("확인하기: " + this.frontUrl + "/events/" + item.eventId());
		return String.join("\n", lines);
	}

	private static String title(EventLevel level) {
		// TODO(BE-4 후속: 등급 상향): 상향이 생기면 알림 행을 만든 시점의 등급(notification.level)으로 정해야 한다.
		// 지금은 이벤트 등급을 그대로 쓴다(CAUTION 알림이 상향 뒤에 늦게 나가면 SUSPECT 제목이 됨)
		return (level == EventLevel.CAUTION) ? CAUTION_TITLE : SUSPECT_TITLE;
	}

	private static String detectedAt(LocalDateTime startedAt, LocalDateTime sendAt) {
		StringBuilder text = new StringBuilder();
		if (startedAt.getYear() != sendAt.getYear()) {
			text.append(startedAt.getYear()).append("년 ");
		}
		if (!startedAt.toLocalDate().equals(sendAt.toLocalDate())) {
			text.append(startedAt.getMonthValue()).append("월 ").append(startedAt.getDayOfMonth()).append("일 ");
		}
		text.append(startedAt.getHour()).append("시 ").append(startedAt.getMinute()).append("분 감지");
		Duration elapsed = Duration.between(startedAt, sendAt);
		if (!elapsed.isNegative() && elapsed.compareTo(Duration.ofMinutes(1)) >= 0) {
			text.append(" (").append(elapsedText(elapsed)).append(" 전)");
		}
		return text.toString();
	}

	private static String elapsedText(Duration elapsed) {
		long minutes = elapsed.toMinutes();
		if (minutes < 60) {
			return minutes + "분";
		}
		long hours = minutes / 60;
		long rest = minutes % 60;
		return (rest == 0) ? hours + "시간" : hours + "시간 " + rest + "분";
	}

}
