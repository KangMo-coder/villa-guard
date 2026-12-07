package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 주민 침입 알림 문구 (D-05, D-10 v2.13, 화면 명세 8.3 표시명)와 운영자 실제 의심 응답 알림 문구(BE-16). 일반 텍스트(parse_mode 없음).
 * 경과 = 보내기 직전 시각 − started_at. 보내는 시각을 인자로 고정한다.
 */
class NotificationMessageFormatterTest {

	private static final String FRONT_URL = "http://10.0.0.5:5173";

	private static final String EVENT_ID = "e0000000-0000-4000-8000-000000000001";

	/** 2026-11-05 23:41:12 감지 */
	private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 11, 5, 23, 41, 12);

	private final NotificationMessageFormatter formatter = new NotificationMessageFormatter(FRONT_URL);

	private static DispatchItem item(EventLevel level, EventAction action, LocalDateTime startedAt) {
		return new DispatchItem(1L, NotificationType.RESIDENT_INTRUSION, LocalDateTime.of(2026, 11, 5, 23, 43, 0),
				920100003L, 0, EVENT_ID, level, action, "201호 현관", startedAt);
	}

	/** 운영자 실제 의심 응답 알림. 등급은 행에 없어 이벤트 등급이 들어오지만 문구에는 쓰지 않는다 */
	private static DispatchItem operatorItem(LocalDateTime startedAt) {
		return new DispatchItem(2L, NotificationType.OPERATOR_SUSPICIOUS, LocalDateTime.of(2026, 11, 5, 23, 43, 0),
				-100900000001L, 0, EVENT_ID, EventLevel.CAUTION, EventAction.LOITERING, "201호 현관", startedAt);
	}

	private String format(LocalDateTime startedAt, LocalDateTime sendAt) {
		return this.formatter.format(item(EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, startedAt), sendAt);
	}

	/** 둘째 줄(감지 시각과 경과) */
	private String timeLine(LocalDateTime startedAt, LocalDateTime sendAt) {
		return format(startedAt, sendAt).split("\n")[1];
	}

	@Test
	@DisplayName("SUSPECT + 침입 시도: 제목·감지 시각·위치·링크. '침입 시도'는 '침입 의심'과 겹쳐서 생략")
	void suspectIntrusion() {
		assertThat(format(STARTED_AT, STARTED_AT.plusSeconds(28))).isEqualTo("""
				침입 의심 감지
				23시 41분 감지
				위치: 201호 현관
				확인하기: http://10.0.0.5:5173/events/e0000000-0000-4000-8000-000000000001""");
	}

	@Test
	@DisplayName("SUSPECT + 다른 행동: 행동 줄을 넣는다")
	void suspectOtherAction() {
		String text = this.formatter.format(item(EventLevel.SUSPECT, EventAction.DOOR_TAMPERING, STARTED_AT),
				STARTED_AT.plusSeconds(198));

		assertThat(text).isEqualTo("""
				침입 의심 감지
				23시 41분 감지 (3분 전)
				행동: 문 열기 반복 시도
				위치: 201호 현관
				확인하기: http://10.0.0.5:5173/events/e0000000-0000-4000-8000-000000000001""");
	}

	@Test
	@DisplayName("CAUTION: 제목 '주의 상황 감지', 행동은 항상 표시")
	void caution() {
		String text = this.formatter.format(item(EventLevel.CAUTION, EventAction.LOITERING, STARTED_AT),
				STARTED_AT.plusSeconds(38));

		assertThat(text).isEqualTo("""
				주의 상황 감지
				23시 41분 감지
				행동: 문 앞 서성거림
				위치: 201호 현관
				확인하기: http://10.0.0.5:5173/events/e0000000-0000-4000-8000-000000000001""");
		assertThat(this.formatter.format(item(EventLevel.CAUTION, EventAction.INTRUSION_ATTEMPT, STARTED_AT),
				STARTED_AT.plusSeconds(38)))
			.contains("\n행동: 침입 시도\n");
	}

	@Test
	@DisplayName("행동 표시명 (화면 명세 8.3)")
	void actionLabels() {
		assertThat(DisplayNames.action(EventAction.INTRUSION_ATTEMPT)).isEqualTo("침입 시도");
		assertThat(DisplayNames.action(EventAction.DOOR_TAMPERING)).isEqualTo("문 열기 반복 시도");
		assertThat(DisplayNames.action(EventAction.REPEATED_KNOCKING)).isEqualTo("반복 두드림");
		assertThat(DisplayNames.action(EventAction.LOITERING)).isEqualTo("문 앞 서성거림");
		assertThat(DisplayNames.action(EventAction.WALL_CLIMBING)).isEqualTo("월담");
		assertThat(DisplayNames.level(EventLevel.CAUTION)).isEqualTo("주의");
		assertThat(DisplayNames.level(EventLevel.SUSPECT)).isEqualTo("침입 의심");
	}

	@Test
	@DisplayName("DispatchItem.toString에는 chat_id가 나오지 않는다 (로그 노출 방지)")
	void dispatchItemHidesChatId() {
		String text = item(EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, STARTED_AT).toString();

		assertThat(text).doesNotContain("920100003").contains("id=1").contains(EVENT_ID);
	}

	@Test
	@DisplayName("모르는 값(null)은 '확인 중'")
	void unknownLabel() {
		assertThat(DisplayNames.action(null)).isEqualTo("확인 중");
		assertThat(DisplayNames.level(null)).isEqualTo("확인 중");
	}

	@Nested
	@DisplayName("운영자 실제 의심 응답 알림 (BE-16)")
	class OperatorSuspicious {

		@Test
		@DisplayName("제목·영역과 감지 시각·응답 문장·운영자 웹 링크(?event=). 등급·행동 줄은 없음")
		void text() {
			assertThat(NotificationMessageFormatterTest.this.formatter.format(operatorItem(STARTED_AT),
					STARTED_AT.plusSeconds(28)))
				.isEqualTo("""
						주민 실제 의심 응답
						201호 현관 · 23시 41분 감지
						주민이 '실제 의심 상황이에요'로 응답했어요
						운영자 웹: http://10.0.0.5:5173/admin/?event=e0000000-0000-4000-8000-000000000001""");
		}

		@Test
		@DisplayName("감지 뒤 오래 지나 응답해도 경과(N분 전)는 붙이지 않는다")
		void noElapsed() {
			assertThat(NotificationMessageFormatterTest.this.formatter.format(operatorItem(STARTED_AT),
					STARTED_AT.plusMinutes(5)).split("\n")[1])
				.isEqualTo("201호 현관 · 23시 41분 감지");
		}

		@Test
		@DisplayName("감지 날짜·연도가 보내는 날과 다르면 주민 알림처럼 날짜·연도를 붙인다")
		void dateAndYear() {
			assertThat(NotificationMessageFormatterTest.this.formatter.format(operatorItem(STARTED_AT),
					LocalDateTime.of(2026, 11, 6, 9, 0, 0)).split("\n")[1])
				.isEqualTo("201호 현관 · 11월 5일 23시 41분 감지");
			assertThat(NotificationMessageFormatterTest.this.formatter.format(
					operatorItem(LocalDateTime.of(2026, 12, 31, 23, 50, 0)), LocalDateTime.of(2027, 1, 1, 0, 10, 0))
				.split("\n")[1])
				.isEqualTo("201호 현관 · 2026년 12월 31일 23시 50분 감지");
		}

		@Test
		@DisplayName("DispatchItem.toString에 운영자 chat_id가 나오지 않는다")
		void hidesChatId() {
			assertThat(operatorItem(STARTED_AT).toString()).doesNotContain("100900000001")
				.contains("type=OPERATOR_SUSPICIOUS");
		}

	}

	@Nested
	@DisplayName("경과 표시")
	class Elapsed {

		@Test
		@DisplayName("59초는 생략, 60초는 (1분 전)")
		void oneMinuteBoundary() {
			assertThat(timeLine(STARTED_AT, STARTED_AT.plusSeconds(59))).isEqualTo("23시 41분 감지");
			assertThat(timeLine(STARTED_AT, STARTED_AT.plusSeconds(60))).isEqualTo("23시 41분 감지 (1분 전)");
		}

		@Test
		@DisplayName("분은 버림: 3분 18초는 (3분 전), 59분 59초는 (59분 전)")
		void minutesFloor() {
			assertThat(timeLine(STARTED_AT, STARTED_AT.plusSeconds(198))).isEqualTo("23시 41분 감지 (3분 전)");
			assertThat(timeLine(STARTED_AT, STARTED_AT.plusMinutes(59).plusSeconds(59)))
				.endsWith("(59분 전)");
		}

		@Test
		@DisplayName("60분 이상: (1시간 전), (1시간 20분 전)")
		void hours() {
			LocalDateTime startedAt = LocalDateTime.of(2026, 11, 5, 21, 20, 5);

			assertThat(timeLine(startedAt, startedAt.plusMinutes(60))).isEqualTo("21시 20분 감지 (1시간 전)");
			assertThat(timeLine(startedAt, LocalDateTime.of(2026, 11, 5, 22, 40, 30)))
				.isEqualTo("21시 20분 감지 (1시간 20분 전)");
		}

		@Test
		@DisplayName("24시간 이상도 시간으로 센다: (26시간 10분 전), 날짜가 붙음")
		void overADay() {
			assertThat(timeLine(STARTED_AT, STARTED_AT.plusHours(26).plusMinutes(10)))
				.isEqualTo("11월 5일 23시 41분 감지 (26시간 10분 전)");
		}

		@Test
		@DisplayName("감지 날짜가 보내는 날과 다르면 날짜를 붙인다 (밤 12시를 넘김)")
		void dateDiffers() {
			assertThat(timeLine(STARTED_AT, LocalDateTime.of(2026, 11, 6, 0, 5, 0)))
				.isEqualTo("11월 5일 23시 41분 감지 (23분 전)");
		}

		@Test
		@DisplayName("연도가 다르면 연도도 붙인다")
		void yearDiffers() {
			LocalDateTime startedAt = LocalDateTime.of(2026, 12, 31, 23, 50, 0);

			assertThat(timeLine(startedAt, LocalDateTime.of(2027, 1, 1, 0, 10, 0)))
				.isEqualTo("2026년 12월 31일 23시 50분 감지 (20분 전)");
		}

		@Test
		@DisplayName("감지 시각이 보내는 시각보다 미래(시계 어긋남)면 경과를 뺀다. 같은 초도 뺀다")
		void futureOrSame() {
			LocalDateTime startedAt = LocalDateTime.of(2026, 11, 5, 23, 42, 30);

			assertThat(timeLine(startedAt, LocalDateTime.of(2026, 11, 5, 23, 41, 50))).isEqualTo("23시 42분 감지");
			assertThat(timeLine(STARTED_AT, STARTED_AT)).isEqualTo("23시 41분 감지");
		}

		@Test
		@DisplayName("정각은 '0분'으로 쓴다")
		void zeroMinute() {
			LocalDateTime startedAt = LocalDateTime.of(2026, 11, 5, 0, 0, 0);

			assertThat(timeLine(startedAt, startedAt.plusSeconds(10))).isEqualTo("0시 0분 감지");
		}

		@Test
		@DisplayName("재시도 때 보내는 시각으로 다시 계산한다 (만들 때 값이 아님)")
		void recalculatedOnRetry() {
			DispatchItem same = item(EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, STARTED_AT);

			assertThat(NotificationMessageFormatterTest.this.formatter.format(same, STARTED_AT.plusMinutes(3)))
				.contains("(3분 전)");
			assertThat(NotificationMessageFormatterTest.this.formatter.format(same, STARTED_AT.plusMinutes(8)))
				.contains("(8분 전)");
		}

	}

}
