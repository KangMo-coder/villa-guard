package com.villaguard.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.villaguard.event.Event;
import com.villaguard.event.EventRepository;
import com.villaguard.event.ResponseType;
import com.villaguard.support.MySqlTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영자 수신처 설정(TELEGRAM_OPERATOR_CHAT_ID)이 비어 있을 때(테스트 기본값)와 트랜잭션 없이 부를 때 (BE-16).
 * 트랜잭션 밖 호출을 확인하려고 클래스에 @Transactional을 두지 않는다. 시드 이벤트를 쓰고 트랜잭션은 매번 롤백한다.
 */
@Testcontainers(disabledWithoutDocker = true)
class OperatorAlertDisabledDbTest extends MySqlTestSupport {

	/** 시드 이벤트 */
	private static final String EVENT_ID = "e0000000-0000-4000-8000-000000000001";

	@Autowired
	private OperatorAlertService service;

	@Autowired
	private EventRepository eventRepository;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	private int operatorRows() {
		return this.jdbc.queryForObject(
				"SELECT COUNT(*) FROM notification WHERE event_id = ? AND type = 'OPERATOR_SUSPICIOUS'", Integer.class,
				EVENT_ID);
	}

	@Test
	@DisplayName("운영자 chat_id 설정이 비어 있으면 '실제 의심' 응답이어도 운영자 알림을 만들지 않는다")
	void noOperatorChatIdCreatesNothing() {
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);

		Boolean created = tx.execute((status) -> {
			status.setRollbackOnly();
			boolean result = this.service.onResponseSaved(this.eventRepository.findById(EVENT_ID).orElseThrow(),
					ResponseType.SUSPICIOUS);
			assertThat(operatorRows()).isZero();
			return result;
		});

		assertThat(created).isFalse();
	}

	@Test
	@DisplayName("운영자 알림 작업은 응답 저장 트랜잭션 안에서만 만든다: 트랜잭션 없이 부르면 예외 (MANDATORY)")
	void requiresExistingTransaction() {
		Event event = this.eventRepository.findById(EVENT_ID).orElseThrow();

		assertThatThrownBy(() -> this.service.onResponseSaved(event, ResponseType.SUSPICIOUS))
			.isInstanceOf(IllegalTransactionStateException.class);
		assertThat(operatorRows()).isZero();
	}

}
