package com.villaguard.common.web;

import java.util.List;

import org.springframework.data.domain.Page;

/**
 * 목록 응답 {items, page, size, total_count} (api-conventions 5장, openapi PageMeta).
 * BE-4(U03 목록)에도 같은 모양이 필요해서, 먼저 머지되는 쪽 기준으로 합친다.
 *
 * @param items 이 페이지의 항목
 * @param page 0부터 시작하는 페이지 번호
 * @param size 요청한 페이지 크기
 * @param totalCount 필터에 맞는 전체 개수
 */
public record PageResponse<T>(List<T> items, int page, int size, long totalCount) {

	/** 조회한 Page의 페이지 정보와, 그 내용을 API 항목으로 바꾼 items로 응답을 만든다 */
	public static <T> PageResponse<T> of(Page<?> page, List<T> items) {
		return new PageResponse<>(items, page.getNumber(), page.getSize(), page.getTotalElements());
	}

}
