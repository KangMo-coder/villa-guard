package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import com.villaguard.common.time.KstTime;
import com.villaguard.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 텔레그램 연결 코드의 시각은 Clock 빈(ClockConfig)으로 정한다 (api-conventions 9장 10분 유효, tables.md 3.4).
 * 고정 시계({@link MutableClock})로 만료 경계를 확인한다.
 * <p>
 * created_at은 DB 기본값(실제 현재 시각)이고 CHECK(expires_at > created_at)가 있어서, 시계는 테스트마다 실제 현재 시각에서 시작한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class TelegramLinkClockDbTest extends TelegramDbTestSupport {

	@TestConfiguration
	static class FixedClock {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(KstTime.now());
		}

	}

	@Autowired
	private MutableClock clock;

	/** 테스트 시작 시각 (초 단위) */
	private LocalDateTime start;

	@BeforeEach
	void resetClock() {
		this.start = KstTime.now();
		this.clock.set(this.start);
	}

	@Test
	@DisplayName("연결 시작: 만료 시각은 시계의 지금 + 10분(초 단위로 자름), 다시 발급하면 이전 코드의 used_at은 시계의 지금")
	void startUsesClock() {
		this.clock.set(this.start.plusNanos(789_000_000));
		TelegramLinkStart first = this.service.start(RESIDENT);
		this.clock.advance(Duration.ofSeconds(30));
		this.service.start(RESIDENT);

		LocalDateTime expiresAt = this.jdbc.queryForObject("SELECT expires_at FROM telegram_link_code WHERE code = ?",
				LocalDateTime.class, codeOf(first));
		assertThat(expiresAt).isEqualTo(this.start.plusMinutes(10));
		assertThat(usedAt(codeOf(first))).isEqualTo(this.start.plusSeconds(30));
	}

	@Test
	@DisplayName("상태: 만료 1초 전(9분 59초)은 PENDING, 정확히 10분이면 EXPIRED")
	void statusExpiryBoundary() {
		this.service.start(RESIDENT);

		this.clock.set(this.start.plusMinutes(10).minusSeconds(1));
		assertThat(this.service.status(RESIDENT).status()).isEqualTo(TelegramLinkStatus.Value.PENDING);

		this.clock.set(this.start.plusMinutes(10));
		assertThat(this.service.status(RESIDENT).status()).isEqualTo(TelegramLinkStatus.Value.EXPIRED);
	}

	@Test
	@DisplayName("/start 연결: 9분 59초면 연결되고 연결 시각·used_at은 시계의 지금")
	void linkJustBeforeExpiry() {
		String code = codeOf(this.service.start(RESIDENT));
		LocalDateTime at = this.start.plusMinutes(10).minusSeconds(1);
		this.clock.set(at);

		assertThat(this.service.linkByCode(code, 920100003L)).isEqualTo(TelegramLinkResult.LINKED);

		assertThat(chatIdOf(RESIDENT)).isEqualTo(920100003L);
		assertThat(this.jdbc.queryForObject("SELECT telegram_linked_at FROM users WHERE id = ?", LocalDateTime.class,
				RESIDENT))
			.isEqualTo(at);
		assertThat(usedAt(code)).isEqualTo(at);
	}

	@Test
	@DisplayName("/start 연결: 정확히 10분이면 EXPIRED이고 연결하지 않으며 코드도 쓰지 않는다")
	void linkAtExpiry() {
		String code = codeOf(this.service.start(RESIDENT));
		this.clock.set(this.start.plusMinutes(10));

		assertThat(this.service.linkByCode(code, 920100003L)).isEqualTo(TelegramLinkResult.EXPIRED);

		assertThat(chatIdOf(RESIDENT)).isNull();
		assertThat(usedAt(code)).isNull();
	}

	@Test
	@DisplayName("해제: 미사용 코드의 used_at은 시계의 지금")
	void unlinkUsesClock() {
		String code = codeOf(this.service.start(RESIDENT));
		this.clock.advance(Duration.ofMinutes(3));

		this.service.unlink(RESIDENT);

		assertThat(usedAt(code)).isEqualTo(this.start.plusMinutes(3).truncatedTo(ChronoUnit.SECONDS));
	}

}
