package com.villaguard.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ApiException.invalid() (BE-4): 코드는 INVALID_REQUEST 고정, @Valid 실패와 같은 문구, 빈 목록이면 errors 없음.
 */
class ApiExceptionTest {

	@Test
	@DisplayName("invalid(errors)는 INVALID_REQUEST와 기본 문구, 칸별 errors를 가진다")
	void invalidWithErrors() {
		ApiException e = ApiException.invalid(List.of(new ErrorResponse.FieldError("ended_at", "started_at보다 앞설 수 없습니다")));

		assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
		assertThat(e.getMessage()).isEqualTo("입력값을 확인해 주세요.");
		assertThat(e.getErrors()).extracting(ErrorResponse.FieldError::field).containsExactly("ended_at");
	}

	@Test
	@DisplayName("invalid에 빈 목록이나 null이 오면 errors는 null (응답에 errors를 넣지 않음)")
	void invalidWithEmptyErrors() {
		assertThat(ApiException.invalid(List.of()).getErrors()).isNull();
		assertThat(ApiException.invalid(null).getErrors()).isNull();
	}

	@Test
	@DisplayName("기존 생성자는 errors 없이 그대로 동작한다")
	void existingConstructors() {
		assertThat(new ApiException(ErrorCode.NOT_FOUND).getErrors()).isNull();
		assertThat(new ApiException(ErrorCode.EVENT_ENDED, "msg").getErrors()).isNull();
		assertThat(new ApiException(ErrorCode.EVENT_ENDED, "msg").getMessage()).isEqualTo("msg");
	}

}
