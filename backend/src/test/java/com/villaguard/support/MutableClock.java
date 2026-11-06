package com.villaguard.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import com.villaguard.common.time.KstTime;

/**
 * 테스트에서 시각을 고정하고 원하는 만큼 앞으로 보내는 시계 (Asia/Seoul). 여러 스레드에서 같이 써도 된다.
 */
public class MutableClock extends Clock {

	private final AtomicReference<Instant> now;

	public MutableClock(LocalDateTime kst) {
		this.now = new AtomicReference<>(kst.atZone(KstTime.ZONE).toInstant());
	}

	public void set(LocalDateTime kst) {
		this.now.set(kst.atZone(KstTime.ZONE).toInstant());
	}

	public void advance(Duration duration) {
		this.now.updateAndGet((instant) -> instant.plus(duration));
	}

	/** 지금 시각 (KST, 잘라내지 않음) */
	public LocalDateTime nowKst() {
		return LocalDateTime.ofInstant(instant(), KstTime.ZONE);
	}

	@Override
	public ZoneId getZone() {
		return KstTime.ZONE;
	}

	@Override
	public Clock withZone(ZoneId zone) {
		throw new UnsupportedOperationException("테스트 시계는 Asia/Seoul만 씀");
	}

	@Override
	public Instant instant() {
		return this.now.get();
	}

}
