package com.villaguard.camera;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotNull;

/**
 * 감시영역 사각형 {x, y, width, height} (openapi Rect, D-16). 원본 전체 프레임 기준 0~1, 좌상단 원점.
 * 워커 config 응답과 A06 영역 요청·응답에서 같이 쓴다. 범위 검사는 A06 감시영역 API에서 한다.
 */
public record RectDto(@NotNull BigDecimal x, @NotNull BigDecimal y, @NotNull BigDecimal width,
		@NotNull BigDecimal height) {

	/** DB 값(DECIMAL(5,4), 예: 0.4200) → 응답 값(0.42). 끝의 0만 지운다 */
	public static RectDto from(NormalizedRect rect) {
		return new RectDto(strip(rect.getX()), strip(rect.getY()), strip(rect.getWidth()), strip(rect.getHeight()));
	}

	static BigDecimal strip(BigDecimal value) {
		return (value == null) ? null : value.stripTrailingZeros();
	}

}
