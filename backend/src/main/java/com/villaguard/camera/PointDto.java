package com.villaguard.camera;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotNull;

/**
 * 도어락 위치 한 점 {x, y} (openapi Point, D-16). 0~1 정규화 좌표.
 */
public record PointDto(@NotNull BigDecimal x, @NotNull BigDecimal y) {

	/** 도어락 위치가 없으면(공용 영역) null */
	public static PointDto from(DoorLockPoint point) {
		if (point == null || point.getX() == null) {
			return null;
		}
		return new PointDto(RectDto.strip(point.getX()), RectDto.strip(point.getY()));
	}

}
