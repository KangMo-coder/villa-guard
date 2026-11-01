package com.villaguard.event;

import java.time.LocalDateTime;

import com.villaguard.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 운영자 판정 (docs/schema.sql operator_verdict, D-06, D-12).
 * 이벤트당 1건이고 재판정이 없어 저장 후 바꾸지 않는다 (tables.md 1.1 A3). 신고 건은 event_id로 신고와 연결된다.
 * 판정자가 OPERATOR인지, 판정과 신고 status를 한 트랜잭션으로 바꾸는지는 BE-8에서 검증한다 (tables.md 1.2)
 */
@Entity
@Table(name = "operator_verdict")
public class OperatorVerdict {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "event_id", nullable = false, unique = true, columnDefinition = "char(36)")
	private Event event;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "operator_id", nullable = false)
	private User operator;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private VerdictType verdict;

	/** 판정 근거, 필수 (내보내기 decision_basis). 공백만 있으면 DB가 막음 (ck_operator_verdict_note) */
	@Column(nullable = false, columnDefinition = "text")
	private String note;

	/** 판정 시각 (내보내기 reviewed_at, D-12 '판정 완료' 기준) */
	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected OperatorVerdict() {
	}

	public OperatorVerdict(Event event, User operator, VerdictType verdict, String note) {
		this.event = event;
		this.operator = operator;
		this.verdict = verdict;
		this.note = note;
	}

	public Long getId() {
		return this.id;
	}

	public Event getEvent() {
		return this.event;
	}

	public User getOperator() {
		return this.operator;
	}

	public VerdictType getVerdict() {
		return this.verdict;
	}

	public String getNote() {
		return this.note;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
