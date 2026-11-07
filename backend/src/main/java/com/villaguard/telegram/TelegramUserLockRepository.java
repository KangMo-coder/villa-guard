package com.villaguard.telegram;

import java.util.Optional;

import com.villaguard.user.User;
import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * 텔레그램 연결 시작·해제·/start 처리에서 사용자 행을 잠근다.
 * 세 요청 모두 사용자 행을 먼저 잠가서 같은 사용자의 요청이 한 줄로 처리되고 잠금 순서가 엇갈리지 않는다.
 * user 패키지의 UserRepository를 바꾸지 않으려고 따로 둔다.
 */
public interface TelegramUserLockRepository extends Repository<User, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from User u where u.id = :id")
	Optional<User> findByIdForUpdate(@Param("id") Long id);

	Optional<User> findById(Long id);

	/** 이 텔레그램 계정이 이미 어떤 사용자에 연결돼 있는지 (uk_users_telegram_chat_id) */
	boolean existsByTelegramChatId(Long telegramChatId);

}
