package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Clock;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.config.TelegramProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 텔레그램이 꺼져 있을 때의 연결 시작. DB를 보기 전에 503으로 끝난다.
 */
class TelegramLinkServiceTest {

	private final TelegramUserLockRepository userLockRepository = mock(TelegramUserLockRepository.class);

	private final TelegramLinkCodeRepository codeRepository = mock(TelegramLinkCodeRepository.class);

	private TelegramLinkService service(TelegramProperties properties) {
		return new TelegramLinkService(properties, this.userLockRepository, this.codeRepository,
				Clock.system(KstTime.ZONE));
	}

	@Test
	@DisplayName("토큰이 없으면 503 SERVICE_UNAVAILABLE, DB는 건드리지 않음")
	void noToken() {
		ApiException e = catchThrowableOfType(ApiException.class,
				() -> service(new TelegramProperties(null, "villa_guard_dev_bot", null, null, null)).start(3L));

		assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);
		assertThat(e.getMessage()).isEqualTo(TelegramLinkService.DISABLED_MESSAGE);
		verifyNoInteractions(this.userLockRepository, this.codeRepository);
	}

	@Test
	@DisplayName("봇 이름이 없어도 503 (딥링크를 만들 수 없음)")
	void noUsername() {
		ApiException e = catchThrowableOfType(ApiException.class,
				() -> service(new TelegramProperties("123:abc", null, null, null, null)).start(3L));

		assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);
		verifyNoInteractions(this.userLockRepository, this.codeRepository);
	}

}
