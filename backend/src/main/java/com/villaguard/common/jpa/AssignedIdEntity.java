package com.villaguard.common.jpa;

import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/**
 * id를 앱(또는 워커)이 직접 넣는 엔티티의 공통 부모 (BE-7).
 * <p>
 * Spring Data {@code save()}는 id가 있으면 기존 행으로 보고 merge(SELECT 후 UPDATE)를 한다.
 * 그러면 같은 event_id로 다시 온 이벤트가 오류 없이 기존 행을 덮어쓸 수 있다(contracts 1.4 멱등 처리와 어긋남).
 * 이 클래스를 상속하면 {@code new}로 만든 객체는 항상 새 행(INSERT)으로 저장되고, 같은 id가 이미 있으면
 * PK 중복 예외({@code DataIntegrityViolationException})가 난다. 멱등 처리는 그 예외나 사전 조회로 각 기능에서 한다.
 * DB에서 읽었거나 한 번 저장한 객체는 기존 행으로 본다.
 */
@MappedSuperclass
public abstract class AssignedIdEntity<ID> implements Persistable<ID> {

	@Transient
	private boolean newEntity = true;

	@Override
	public boolean isNew() {
		return this.newEntity;
	}

	@PostPersist
	@PostLoad
	void markNotNew() {
		this.newEntity = false;
	}

}
