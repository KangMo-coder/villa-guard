package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 봇의 /start {코드} 처리 (아키텍처 흐름 C 3·5번, tables.md 3.4). 사용자 행을 먼저 잠그고 코드를 확인한다.
 * 커밋·정리 방식은 {@link TelegramDbTestSupport}.
 */
@Testcontainers(disabledWithoutDocker = true)
class TelegramLinkByCodeDbTest extends TelegramDbTestSupport {

	private static final long CHAT = 920100003L;

	private static final long OTHER_CHAT = 920100004L;

	@Test
	@DisplayName("유효한 코드: chat_id·연결 시각을 저장하고 코드 used_at 기록, 상태 LINKED")
	void links() {
		String code = codeOf(this.service.start(RESIDENT));

		TelegramLinkResult result = this.service.linkByCode(code, CHAT);

		assertThat(result).isEqualTo(TelegramLinkResult.LINKED);
		assertThat(chatIdOf(RESIDENT)).isEqualTo(CHAT);
		assertThat(this.jdbc.queryForObject("SELECT telegram_linked_at FROM users WHERE id = ?",
				LocalDateTime.class, RESIDENT))
			.isNotNull();
		assertThat(usedAt(code)).isNotNull();
		assertThat(this.service.status(RESIDENT).status()).isEqualTo(TelegramLinkStatus.Value.LINKED);
	}

	@Test
	@DisplayName("같은 메시지를 다시 처리(재시작 후 다시 받음): ALREADY_LINKED이고 바뀌는 것 없음")
	void sameMessageAgain() {
		String code = codeOf(this.service.start(RESIDENT));
		this.service.linkByCode(code, CHAT);
		LocalDateTime firstUsedAt = usedAt(code);

		TelegramLinkResult again = this.service.linkByCode(code, CHAT);

		assertThat(again).isEqualTo(TelegramLinkResult.ALREADY_LINKED);
		assertThat(chatIdOf(RESIDENT)).isEqualTo(CHAT);
		assertThat(usedAt(code)).isEqualTo(firstUsedAt);
	}

	@Test
	@DisplayName("만료된 코드: EXPIRED이고 연결하지 않음")
	void expiredCode() {
		String code = codeOf(this.service.start(RESIDENT));
		expire(code);

		assertThat(this.service.linkByCode(code, CHAT)).isEqualTo(TelegramLinkResult.EXPIRED);
		assertThat(chatIdOf(RESIDENT)).isNull();
	}

	@Test
	@DisplayName("다시 발급해서 무효가 된 이전 코드: EXPIRED")
	void invalidatedCode() {
		String first = codeOf(this.service.start(RESIDENT));
		this.service.start(RESIDENT);

		assertThat(this.service.linkByCode(first, CHAT)).isEqualTo(TelegramLinkResult.EXPIRED);
		assertThat(chatIdOf(RESIDENT)).isNull();
	}

	@Test
	@DisplayName("연결 취소(해제)로 무효가 된 코드: EXPIRED")
	void cancelledCode() {
		String code = codeOf(this.service.start(RESIDENT));
		this.service.unlink(RESIDENT);

		assertThat(this.service.linkByCode(code, CHAT)).isEqualTo(TelegramLinkResult.EXPIRED);
		assertThat(chatIdOf(RESIDENT)).isNull();
	}

	@Test
	@DisplayName("없는 코드: 있는지 알려 주지 않고 EXPIRED와 같은 안내")
	void unknownCode() {
		assertThat(this.service.linkByCode("no_such_code", CHAT)).isEqualTo(TelegramLinkResult.EXPIRED);
	}

	@Test
	@DisplayName("이미 쓴 코드를 다른 채팅에서 누름(링크 유출): EXPIRED이고 먼저 연결한 채팅은 그대로")
	void usedCodeFromOtherChat() {
		String code = codeOf(this.service.start(RESIDENT));
		this.service.linkByCode(code, CHAT);

		assertThat(this.service.linkByCode(code, OTHER_CHAT)).isEqualTo(TelegramLinkResult.EXPIRED);
		assertThat(chatIdOf(RESIDENT)).isEqualTo(CHAT);
	}

	@Test
	@DisplayName("이 텔레그램이 이미 다른 주민에 연결됨: CHAT_TAKEN, 연결하지 않고 코드는 그대로 둠(해제 후 다시 누를 수 있게)")
	void chatTakenByOtherUser() {
		link(OTHER_RESIDENT, CHAT);
		String code = codeOf(this.service.start(RESIDENT));

		assertThat(this.service.linkByCode(code, CHAT)).isEqualTo(TelegramLinkResult.CHAT_TAKEN);
		assertThat(chatIdOf(RESIDENT)).isNull();
		assertThat(chatIdOf(OTHER_RESIDENT)).isEqualTo(CHAT);
		assertThat(usedAt(code)).isNull();
	}

	@Test
	@DisplayName("연결한 뒤 연결 시작은 409 (연결로 코드를 썼으므로 미사용 코드 없음)")
	void startAfterLinkIsConflict() {
		String code = codeOf(this.service.start(RESIDENT));
		this.service.linkByCode(code, CHAT);

		ApiException e = catchThrowableOfType(ApiException.class, () -> this.service.start(RESIDENT));

		assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TELEGRAM_ALREADY_LINKED);
		assertThat(unusedCount(RESIDENT)).isZero();
	}

	@Test
	@DisplayName("같은 코드를 두 채팅이 동시에 누름: 하나만 LINKED, 다른 하나는 EXPIRED (사용자 행 잠금)")
	void sameCodeConcurrently() throws Exception {
		for (int round = 0; round < 5; round++) {
			this.service.unlink(RESIDENT);
			String code = codeOf(this.service.start(RESIDENT));

			List<TelegramLinkResult> results = runTogether(() -> this.service.linkByCode(code, CHAT),
					() -> this.service.linkByCode(code, OTHER_CHAT));

			assertThat(results).containsExactlyInAnyOrder(TelegramLinkResult.LINKED, TelegramLinkResult.EXPIRED);
			assertThat(chatIdOf(RESIDENT)).isIn(CHAT, OTHER_CHAT);
		}
	}

	@Test
	@DisplayName("/start와 연결 시작(재발급)이 동시에 와도 교착 없이 둘 중 하나로 정리된다")
	void startAndReissueConcurrently() throws Exception {
		for (int round = 0; round < 5; round++) {
			this.service.unlink(RESIDENT);
			String code = codeOf(this.service.start(RESIDENT));

			List<Object> results = runTogether(() -> this.service.linkByCode(code, CHAT), () -> {
				try {
					return this.service.start(RESIDENT);
				}
				catch (ApiException e) {
					return e.getErrorCode();
				}
			});

			if (results.get(0) == TelegramLinkResult.LINKED) {
				// /start가 먼저: 연결 시작은 409
				assertThat(results.get(1)).isEqualTo(ErrorCode.TELEGRAM_ALREADY_LINKED);
				assertThat(chatIdOf(RESIDENT)).isEqualTo(CHAT);
			}
			else {
				// 재발급이 먼저: 이전 코드는 무효라 만료 안내, 새 코드가 대기 중
				assertThat(results.get(0)).isEqualTo(TelegramLinkResult.EXPIRED);
				assertThat(results.get(1)).isInstanceOf(TelegramLinkStart.class);
				assertThat(chatIdOf(RESIDENT)).isNull();
				assertThat(unusedCount(RESIDENT)).isEqualTo(1);
			}
		}
	}

	/** 두 작업을 시작 신호에 맞춰 동시에 돌린다. 교착·잠금 오류가 나면 ExecutionException */
	@SafeVarargs
	private static <T> List<T> runTogether(Callable<? extends T>... tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
		try {
			CountDownLatch go = new CountDownLatch(1);
			List<Future<? extends T>> futures = new ArrayList<>();
			for (Callable<? extends T> task : tasks) {
				futures.add(pool.submit(() -> {
					go.await();
					return task.call();
				}));
			}
			go.countDown();
			List<T> results = new ArrayList<>();
			for (Future<? extends T> future : futures) {
				results.add(future.get(30, TimeUnit.SECONDS));
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

}
