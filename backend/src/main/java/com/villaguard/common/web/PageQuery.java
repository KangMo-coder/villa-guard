package com.villaguard.common.web;

import java.util.ArrayList;
import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * 목록 요청의 page·size 검증 (api-conventions 5장, openapi Page·Size).
 * page는 0 이상, size는 1~100. 어긋나면 400 INVALID_REQUEST + errors(field = page / size).
 * 숫자가 아닌 값은 컨트롤러 바인딩에서 400이 된다(GlobalExceptionHandler).
 */
public final class PageQuery {

	public static final int DEFAULT_SIZE = 20;

	public static final int MAX_SIZE = 100;

	private PageQuery() {
	}

	/** page·size가 범위를 벗어나면 400. 컨트롤러에서 서비스를 부르기 전에 확인한다 */
	public static void validate(int page, int size) {
		List<ErrorResponse.FieldError> errors = new ArrayList<>();
		if (page < 0) {
			errors.add(new ErrorResponse.FieldError("page", "0 이상이어야 해요."));
		}
		if (size < 1 || size > MAX_SIZE) {
			errors.add(new ErrorResponse.FieldError("size", "1~" + MAX_SIZE + " 사이여야 해요."));
		}
		if (!errors.isEmpty()) {
			throw ApiException.invalid(errors);
		}
	}

	/** 검증한 뒤 정렬을 붙여 Pageable로 만든다 */
	public static Pageable of(int page, int size, Sort sort) {
		validate(page, size);
		return PageRequest.of(page, size, sort);
	}

}
