package com.villaguard.operator;

import java.util.List;

import com.villaguard.camera.PointDto;
import com.villaguard.camera.RectDto;
import com.villaguard.camera.ZoneType;

/**
 * 영역 생성·수정 요청에 공통으로 있는 칸.
 */
public interface ZoneFields {

	String name();

	ZoneType type();

	RectDto rect();

	PointDto doorLockPoint();

	List<Long> unitIds();

}
