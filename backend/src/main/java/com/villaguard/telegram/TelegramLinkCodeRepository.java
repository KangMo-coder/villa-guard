package com.villaguard.telegram;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 텔레그램 연결 코드 (tables.md 3.4). 사용자 행을 잠근 뒤에 부른다(TelegramUserLockRepository).
 */
public interface TelegramLinkCodeRepository extends JpaRepository<TelegramLinkCode, String> {

	/**
	 * 그 사용자의 미사용 코드를 모두 무효로 한다(used_at 기록). 다시 발급할 때와 연결 해제·취소 때 부른다.
	 * 그래서 미사용 코드는 사용자당 최대 1개다.
	 */
	@Modifying(flushAutomatically = true)
	@Query("update TelegramLinkCode c set c.usedAt = :now where c.user.id = :userId and c.usedAt is null")
	int invalidateUnused(@Param("userId") Long userId, @Param("now") LocalDateTime now);

	/**
	 * 코드를 발급받은 사용자 id. /start 처리에서 사용자 행을 먼저 잠그려고 엔티티가 아니라 id만 읽는다
	 * (엔티티를 먼저 읽으면 잠근 뒤 다시 읽어도 영속성 컨텍스트의 이전 값이 남는다)
	 */
	@Query("select c.user.id from TelegramLinkCode c where c.code = :code")
	Optional<Long> findUserIdByCode(@Param("code") String code);

	/** 미사용 코드 (최대 1개, invalidateUnused 참고). 연결 상태 판단에 쓴다 */
	Optional<TelegramLinkCode> findFirstByUser_IdAndUsedAtIsNullOrderByCreatedAtDesc(Long userId);

}
