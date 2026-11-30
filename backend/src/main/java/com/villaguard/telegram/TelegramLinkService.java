package com.villaguard.telegram;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Objects;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.config.TelegramProperties;
import com.villaguard.user.Role;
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
 * 잠금: 쓰기 트랜잭션은 READ COMMITTED이고 사용자 행을 FOR UPDATE로 먼저 잠근다(연결 시작·해제는 첫 조회, /start는
 * 코드의 사용자 id를 잠금 없이 읽은 다음). 같은 사용자의 발급·해제·연결이 한 줄로 처리되고 잠금 순서가 엇갈리지 않는다.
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

	/** 현재 시각 (ClockConfig, Asia/Seoul). 테스트에서 고정 시계로 바꿔 만료 경계를 확인한다 */
	private final Clock clock;

	public TelegramLinkService(TelegramProperties properties, TelegramUserLockRepository userLockRepository,
			TelegramLinkCodeRepository codeRepository, Clock clock) {
		this.properties = properties;
		this.userLockRepository = userLockRepository;
		this.codeRepository = codeRepository;
		this.clock = clock;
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
		LocalDateTime now = now();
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
			.map((code) -> now().isBefore(code.getExpiresAt()) ? TelegramLinkStatus.pending(code.getExpiresAt())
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
		this.codeRepository.invalidateUnused(userId, now());
	}

	/**
	 * 봇이 받은 /start {코드}로 텔레그램 계정을 연결한다 (아키텍처 흐름 C 3·5번).
	 * <ol>
	 * <li>코드의 사용자 id만 잠금 없이 읽고, 그 사용자 행을 FOR UPDATE로 잠근 뒤 코드를 읽는다.
	 * 연결 시작·해제와 같은 순서(사용자 행 먼저)라 교착이 생기지 않고, 같은 코드를 동시에 눌러도 한 줄로 처리된다</li>
	 * <li>이 채팅이 이미 그 사용자에 연결돼 있으면 ALREADY_LINKED. 같은 메시지를 다시 받아도(재시작 후) 결과가 같다</li>
	 * <li>코드가 없거나, 썼거나, 무효거나, 만료면 EXPIRED</li>
	 * <li>이 텔레그램이 다른 사용자에 연결돼 있으면 CHAT_TAKEN. 코드는 쓰지 않은 채로 둬서 그쪽을 해제한 뒤 다시 누를 수 있다</li>
	 * <li>그 밖에는 chat_id·연결 시각 저장, 코드 used_at 기록</li>
	 * </ol>
	 * 두 사용자가 같은 텔레그램을 동시에 연결하면 뒤쪽은 UK 위반(DataIntegrityViolationException)이 난다. 부르는 쪽에서
	 * CHAT_TAKEN과 같이 안내한다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public TelegramLinkResult linkByCode(String code, long chatId) {
		Long userId = this.codeRepository.findUserIdByCode(code).orElse(null);
		if (userId == null) {
			return TelegramLinkResult.EXPIRED;
		}
		User user = lockUser(userId);
		if (Objects.equals(user.getTelegramChatId(), chatId)) {
			return TelegramLinkResult.ALREADY_LINKED;
		}
		TelegramLinkCode linkCode = this.codeRepository.findById(code).orElse(null);
		LocalDateTime now = now();
		if (linkCode == null || linkCode.getUsedAt() != null || !now.isBefore(linkCode.getExpiresAt())
				|| user.getTelegramChatId() != null || user.getRole() != Role.RESIDENT) {
			return TelegramLinkResult.EXPIRED;
		}
		if (this.userLockRepository.existsByTelegramChatId(chatId)) {
			return TelegramLinkResult.CHAT_TAKEN;
		}
		user.linkTelegram(chatId, now);
		linkCode.markUsed(now);
		// UK 위반을 이 메서드 안에서 드러나게 한다
		this.codeRepository.flush();
		return TelegramLinkResult.LINKED;
	}

	/** 지금 시각 (KST, 초 단위). DATETIME 컬럼과 같은 정밀도로 비교·저장한다 */
	private LocalDateTime now() {
		return LocalDateTime.now(this.clock).truncatedTo(ChronoUnit.SECONDS);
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
