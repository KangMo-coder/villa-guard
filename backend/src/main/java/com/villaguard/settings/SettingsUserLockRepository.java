package com.villaguard.settings;

import java.util.Optional;

import com.villaguard.user.User;
import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * 주의 알림 설정 조회·변경용 사용자 조회.
 * 변경은 사용자 행을 먼저 잠근다. Hibernate는 바뀐 엔티티를 저장할 때 모든 컬럼을 UPDATE하므로, 잠그지 않으면
 * 읽은 뒤에 커밋된 텔레그램 연결·해제(chat_id)를 읽은 때의 값으로 덮어쓸 수 있다. 텔레그램 연결 시작·해제·/start도
 * 사용자 행을 먼저 잠근다(TelegramUserLockRepository).
 * user 패키지의 UserRepository를 바꾸지 않으려고 따로 둔다.
 */
public interface SettingsUserLockRepository extends Repository<User, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from User u where u.id = :id")
	Optional<User> findByIdForUpdate(@Param("id") Long id);

	Optional<User> findById(Long id);

}
