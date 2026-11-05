package com.villaguard.telegram;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.common.time.KstTime;
import com.villaguard.config.TelegramProperties;
import com.villaguard.user.User;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * U07 텔레그램 연결 시작·상태·해제 (아키텍처 흐름 C, api-conventions 8.3·9장, tables.md 3.4).
 * <ul>
 * <li>연결 코드: 10분 유효, 한 번만 사용. 다시 발급하면 이전 미사용 코드는 무효(used_at 기록)</li>
 * <li>이미 연결돼 있으면 409 TELEGRAM_ALREADY_LINKED. 다른 텔레그램 계정으로 바꾸려면 먼저 해제</li>
 * <li>텔레그램이 꺼져 있으면(토큰이나 봇 이름 없음) 연결 시작은 503 SERVICE_UNAVAILABLE. 상태 조회·해제는 그대로 동작</li>
 * </ul>
 * 잠금: 쓰기 트랜잭션은 READ COMMITTED이고 첫 조회로 사용자 행을 FOR UPDATE로 잠근다. 봇의 /start 처리도 사용자 행을 먼저
 * 잠가서, 같은 사용자의 발급·해제·연결이 한 줄로 처리되고 잠금 순서가 엇갈리지 않는다.
 */
@Service
public class TelegramLinkService {

	/** 연결 코드 유효 기간 (api-conventions 9장) */
	static final Duration CODE_TTL = Duration.ofMinutes(10);

	/** 텔레그램이 꺼져 있을 때 POST 503 문구 */
	static final String DISABLED_MESSAGE = "텔레그램 알림을 지금 사용할 수 없어요. 운영자에게 문의해 주세요.";

	/** 24바이트 → base64url 32자. ck_tlc_code_format(^[A-Za-z0-9_-]{1,64}$)과 딥링크 start 제한(64자) 안 */
	private static final int CODE_BYTES = 24;

	private static final String DEEP_LINK = "https://t.me/%s?start=%s";

	private final SecureRandom random = new SecureRandom();

	private final TelegramProperties properties;

	private final TelegramUserLockRepository userLockRepository;

	private final TelegramLinkCodeRepository codeRepository;

	public TelegramLinkService(TelegramProperties properties, TelegramUserLockRepository userLockRepository,
			TelegramLinkCodeRepository codeRepository) {
		this.properties = properties;
		this.userLockRepository = userLockRepository;
		this.codeRepository = codeRepository;
	}

	/** 연결 코드를 발급하고 딥링크를 돌려준다. 이전 미사용 코드는 무효로 한다 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public TelegramLinkStart start(Long userId) {
		if (!this.properties.enabled()) {
			throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, DISABLED_MESSAGE);
		}
		User user = lockUser(userId);
		if (user.getTelegramChatId() != null) {
			throw new ApiException(ErrorCode.TELEGRAM_ALREADY_LINKED);
		}
		LocalDateTime now = KstTime.now();
		this.codeRepository.invalidateUnused(userId, now);
		String code = newCode();
		LocalDateTime expiresAt = now.plus(CODE_TTL);
		this.codeRepository.save(new TelegramLinkCode(code, user, expiresAt));
		return TelegramLinkStart.of(DEEP_LINK.formatted(this.properties.botUsername(), code), expiresAt);
	}

	/**
	 * 연결 상태 (api-conventions 8.3). 미사용 코드는 최대 1개라 "최근 코드"는 그 코드다
	 * (그보다 늦은 코드가 있었다면 이 코드는 무효가 됐을 것).
	 */
	@Transactional(readOnly = true)
	public TelegramLinkStatus status(Long userId) {
		User user = this.userLockRepository.findById(userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (user.getTelegramChatId() != null) {
			return TelegramLinkStatus.linked(user.getTelegramLinkedAt());
		}
		return this.codeRepository.findFirstByUser_IdAndUsedAtIsNullOrderByCreatedAtDesc(userId)
			.map((code) -> KstTime.now().isBefore(code.getExpiresAt()) ? TelegramLinkStatus.pending(code.getExpiresAt())
					: TelegramLinkStatus.expired())
			.orElseGet(TelegramLinkStatus::notLinked);
	}

	/**
	 * 연결 해제(연결됨) 또는 연결 취소(연결 대기). chat_id를 지우고 미사용 코드도 무효로 한다.
	 * 이미 미연결이어도 그대로 끝난다(재시도 안전). 웹 이벤트 내역은 그대로다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void unlink(Long userId) {
		User user = lockUser(userId);
		if (user.getTelegramChatId() != null) {
			user.unlinkTelegram();
		}
		this.codeRepository.invalidateUnused(userId, KstTime.now());
	}

	private User lockUser(Long userId) {
		return this.userLockRepository.findByIdForUpdate(userId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	private String newCode() {
		byte[] bytes = new byte[CODE_BYTES];
		this.random.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

}
