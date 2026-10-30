package com.villaguard.event;

/**
 * 주민 응답 3종 (user_response.response, D-06).
 */
public enum ResponseType {

	/** 정상이에요. 오탐 신고(U05) 제출 때만 신고와 같은 트랜잭션으로 저장 (D-06) */
	NORMAL,

	/** 실제 의심 상황이에요 */
	SUSPICIOUS,

	/** 잘 모르겠어요 */
	UNSURE

}
