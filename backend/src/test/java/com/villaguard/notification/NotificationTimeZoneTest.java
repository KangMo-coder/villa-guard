package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;

import com.villaguard.common.time.ClockConfig;
import com.villaguard.common.time.KstTime;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.telegram.TelegramClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 배포 이미지(EC2, eclipse-temurin)는 JVM 기본 시간대가 UTC다. 그래도 발송 시각·감지 시각이 한국 시간으로 계산되는지 본다.
 * 테스트 동안만 JVM 기본 시간대를 UTC로 바꾸고 끝나면 원래대로 되돌린다.
 */
class NotificationTimeZoneTest {

	private TimeZone original;

	@BeforeEach
	void useUtcAsJvmDefault() {
		this.original = TimeZone.getDefault();
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
	}

	@AfterEach
	void restoreJvmDefault() {
		TimeZone.setDefault(this.original);
	}

	@Test
	@DisplayName("JVM 기본이 UTC여도 발송 작업자 시계(ClockConfig)는 한국 시간")
	void clockIsKst() {
		Clock clock = new ClockConfig().clock();

		assertThat(TimeZone.getDefault().getID()).isEqualTo("UTC");
		assertThat(clock.getZone()).isEqualTo(KstTime.ZONE);
		LocalDateTime kstWallClock = ZonedDateTime.now(KstTime.ZONE).toLocalDateTime();
		assertThat(Duration.between(kstWallClock, LocalDateTime.now(clock)).abs()).isLessThan(Duration.ofSeconds(5));
	}

	@Test
	@DisplayName("JVM 기본이 UTC여도 알림 문구는 '23시 41분 감지' (UTC 14시로 나오거나 날짜·경과가 붙지 않음)")
	void messageUsesKst() {
		// 같은 순간을 운영 시계와 같은 시간대(ClockConfig)로 고정: 2026-11-05 23:41:50 KST = 14:41:50 UTC
		Clock clock = Clock.fixed(ZonedDateTime.of(2026, 11, 5, 23, 41, 50, 0, KstTime.ZONE).toInstant(),
				new ClockConfig().clock().getZone());
		NotificationSendService service = mock(NotificationSendService.class);
		TelegramClient client = mock(TelegramClient.class);
		LocalDateTime token = LocalDateTime.of(2026, 11, 5, 23, 43, 50);
		given(service.claim(anyInt())).willReturn(new ClaimedBatch(List.of(1L), token));
		// DB의 started_at(KST 벽시계 값)
		given(service.prepare(1L, token)).willReturn(Optional.of(new DispatchItem(1L,
				NotificationType.RESIDENT_INTRUSION, token, 920100003L, 0,
				"e0000000-0000-4000-8000-000000000001", EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT, "201호 현관",
				LocalDateTime.of(2026, 11, 5, 23, 41, 12))));
		NotificationDispatcher dispatcher = new NotificationDispatcher(service, client,
				new NotificationMessageFormatter("http://localhost:5173"), clock, (duration) -> {
				});

		dispatcher.runOnce();

		ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
		then(client).should().sendMessage(anyLong(), text.capture());
		assertThat(text.getValue().split("\n")[1]).isEqualTo("23시 41분 감지");
		then(service).should().recordSent(1L, token, LocalDateTime.of(2026, 11, 5, 23, 41, 50));
	}

}
