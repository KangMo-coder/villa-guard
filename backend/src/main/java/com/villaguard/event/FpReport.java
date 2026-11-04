package com.villaguard.event;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 오탐 신고 (docs/schema.sql fp_report, D-06, D-07, D-11).
 * <ul>
 * <li>이벤트당 1건 (uk_fp_report_event). 여러 기기 동시 제출도 DB가 막는다 → 409</li>
 * <li>NORMAL 응답 1건에 신고 0..1건 (uk_fp_report_response). 신고자는 그 응답의 사용자</li>
 * <li>status는 판정 저장과 같은 트랜잭션에서 REVIEWED로 바꾼다 (BE-8)</li>
 * </ul>
 */
@Entity
@Table(name = "fp_report")
public class FpReport {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "event_id", nullable = false, unique = true, columnDefinition = "char(36)")
	private Event event;

	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "response_id", nullable = false, unique = true)
	private UserResponse response;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private ReportReason reason;

	/** 선택 설명 (내보내기 report_memo) */
	@Column(columnDefinition = "text")
	private String detail;

	/** 학습 활용 동의, 기본 미동의 (D-11) */
	@Column(name = "training_consent", nullable = false)
	private boolean trainingConsent;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private ReportStatus status = ReportStatus.PENDING;

	@Generated
	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected FpReport() {
	}

	public FpReport(Event event, UserResponse response, ReportReason reason, String detail,
			boolean trainingConsent) {
		this.event = event;
		this.response = response;
		this.reason = reason;
		this.detail = detail;
		this.trainingConsent = trainingConsent;
	}

	/**
	 * 운영자 판정과 같은 트랜잭션에서 검토 완료로 바꾼다 (D-06, tables.md 1.2).
	 * 판정은 이벤트당 1회라 다시 PENDING으로 돌리는 메서드는 두지 않는다.
	 */
	public void markReviewed() {
		this.status = ReportStatus.REVIEWED;
	}

	public Long getId() {
		return this.id;
	}

	public Event getEvent() {
		return this.event;
	}

	public UserResponse getResponse() {
		return this.response;
	}

	public ReportReason getReason() {
		return this.reason;
	}

	public String getDetail() {
		return this.detail;
	}

	public boolean isTrainingConsent() {
		return this.trainingConsent;
	}

	public ReportStatus getStatus() {
		return this.status;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

}
