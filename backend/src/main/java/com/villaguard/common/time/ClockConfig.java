package com.villaguard.common.time;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 현재 시각을 주입받아 쓰는 코드용 시계 (Asia/Seoul). 테스트에서 고정 시계로 바꿔 끼울 수 있다.
 * 지금은 알림 발송 작업자와 텔레그램 연결(TelegramLinkService)이 쓴다. 다른 코드는 그대로 {@link KstTime#now()}를 써도 된다.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

	@Bean
	public Clock clock() {
		return Clock.system(KstTime.ZONE);
	}

}
