package com.villaguard.notification;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;

/**
 * 텔레그램 알림 문구. parse_mode 없는 일반 텍스트.
 * <p>
 * 주민 침입 알림 (D-05, D-10 v2.13, 화면 명세 8.3, contracts 5장)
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
 * 운영자 실제 의심 응답 알림(BE-16, D-10). 문구는 문서에 정해진 것이 없어 BE-16 PR에서 정했다.
 * <pre>
 * 주민 실제 의심 응답
 * 201호 현관 · 23시 41분 감지      ← 날짜·연도는 주민 알림과 같은 규칙, 경과는 붙이지 않는다
 * 주민이 '실제 의심 상황이에요'로 응답했어요
 * 운영자 웹: {FRONT_URL}/admin/?event={event_id}
 * </pre>
 * 경과를 붙이지 않는 이유: 응답은 감지 뒤 언제든 올 수 있어서, 감지 시각 기준 경과("2시간 전")가 붙으면
 * 응답이 오래된 것처럼 읽힌다. 운영자 웹 링크의 ?event=는 운영자 웹이 읽게 되면 그 이벤트가 바로 열린다.
 */
public class NotificationMessageFormatter {

	/** SUSPECT 알림 제목 (D-05) */
	static final String SUSPECT_TITLE = "침입 의심 감지";

	/** CAUTION 알림 제목 (화면 명세 8.3) */
	static final String CAUTION_TITLE = "주의 상황 감지";

	/** 운영자 실제 의심 응답 알림 제목 (BE-16) */
	static final String OPERATOR_SUSPICIOUS_TITLE = "주민 실제 의심 응답";

	/** 운영자 실제 의심 응답 알림 본문 (U04 응답 버튼 문구) */
	static final String OPERATOR_SUSPICIOUS_BODY = "주민이 '실제 의심 상황이에요'로 응답했어요";

	private final String frontUrl;

	/** @param frontUrl 주민 웹 주소, 끝의 / 없이 (TelegramProperties.frontUrl). 운영자 웹은 그 아래 /admin/ */
	public NotificationMessageFormatter(String frontUrl) {
		this.frontUrl = frontUrl;
	}

	/**
	 * @param item 발송 직전 확인을 마친 알림
	 * @param sendAt 보내기 직전 시각 (KST)
	 */
	public String format(DispatchItem item, LocalDateTime sendAt) {
		if (item.type() == NotificationType.OPERATOR_SUSPICIOUS) {
			return formatOperatorSuspicious(item, sendAt);
		}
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

	/** 제목은 알림 작업을 만든 때의 등급(DispatchItem.level = notification.level)으로 정한다 */
	private static String title(EventLevel level) {
		return (level == EventLevel.CAUTION) ? CAUTION_TITLE : SUSPECT_TITLE;
	}

	/** 운영자 실제 의심 응답 알림. 감지 시각만 쓰고 경과는 붙이지 않는다 */
	private String formatOperatorSuspicious(DispatchItem item, LocalDateTime sendAt) {
		return String.join("\n", OPERATOR_SUSPICIOUS_TITLE,
				item.zoneName() + " · " + detectedTime(item.startedAt(), sendAt), OPERATOR_SUSPICIOUS_BODY,
				"운영자 웹: " + this.frontUrl + "/admin/?event=" + item.eventId());
	}

	/** 감지 시각 + 경과 (주민 알림) */
	private static String detectedAt(LocalDateTime startedAt, LocalDateTime sendAt) {
		StringBuilder text = new StringBuilder(detectedTime(startedAt, sendAt));
		Duration elapsed = Duration.between(startedAt, sendAt);
		if (!elapsed.isNegative() && elapsed.compareTo(Duration.ofMinutes(1)) >= 0) {
			text.append(" (").append(elapsedText(elapsed)).append(" 전)");
		}
		return text.toString();
	}

	/** "23시 41분 감지". 감지 날짜가 보내는 날과 다르면 날짜를, 연도가 다르면 연도도 붙인다 */
	private static String detectedTime(LocalDateTime startedAt, LocalDateTime sendAt) {
		StringBuilder text = new StringBuilder();
		if (startedAt.getYear() != sendAt.getYear()) {
			text.append(startedAt.getYear()).append("년 ");
		}
		if (!startedAt.toLocalDate().equals(sendAt.toLocalDate())) {
			text.append(startedAt.getMonthValue()).append("월 ").append(startedAt.getDayOfMonth()).append("일 ");
		}
		text.append(startedAt.getHour()).append("시 ").append(startedAt.getMinute()).append("분 감지");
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
