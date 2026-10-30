package com.villaguard.camera;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * 감시영역 사각형 (D-16). 원본 전체 프레임 기준 0~1, 좌상단 원점.
 * 범위 검사는 DB CHECK(ck_zone_rect)가 하고, 입력 검증은 BE-8 감시영역 API에서 한다.
 */
@Embeddable
public class NormalizedRect {

	@Column(name = "rect_x", nullable = false, precision = 5, scale = 4)
	private BigDecimal x;

	@Column(name = "rect_y", nullable = false, precision = 5, scale = 4)
	private BigDecimal y;

	@Column(name = "rect_width", nullable = false, precision = 5, scale = 4)
	private BigDecimal width;

	@Column(name = "rect_height", nullable = false, precision = 5, scale = 4)
	private BigDecimal height;

	protected NormalizedRect() {
	}

	public NormalizedRect(BigDecimal x, BigDecimal y, BigDecimal width, BigDecimal height) {
		this.x = x;
		this.y = y;
		this.width = width;
		this.height = height;
	}

	public BigDecimal getX() {
		return this.x;
	}

	public BigDecimal getY() {
		return this.y;
	}

	public BigDecimal getWidth() {
		return this.width;
	}

	public BigDecimal getHeight() {
		return this.height;
	}

}
