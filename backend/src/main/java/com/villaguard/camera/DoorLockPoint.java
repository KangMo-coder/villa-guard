package com.villaguard.camera;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * 도어락 위치 door_lock_point (D-16). 0~1 정규화 좌표, 모델 입력의 16번째 점.
 * 세대 전용 영역은 필수, 공용 영역은 선택. 두 컬럼이 모두 NULL이면 Zone에서 null로 읽힌다.
 */
@Embeddable
public class DoorLockPoint {

	@Column(name = "door_lock_x", precision = 5, scale = 4)
	private BigDecimal x;

	@Column(name = "door_lock_y", precision = 5, scale = 4)
	private BigDecimal y;

	protected DoorLockPoint() {
	}

	public DoorLockPoint(BigDecimal x, BigDecimal y) {
		this.x = x;
		this.y = y;
	}

	public BigDecimal getX() {
		return this.x;
	}

	public BigDecimal getY() {
		return this.y;
	}

}
