package com.villaguard.clip;

/**
 * 클립 저장소 작업 실패. 로그에 남겨도 되는 요약만 담는다.
 * <p>
 * S3 권한 오류 메시지에는 역할 ARN(계정 번호)과 버킷 이름이 들어갈 수 있어서 SDK 예외를 원인(cause)으로 붙이지 않고,
 * 작업 이름·HTTP 상태·S3 오류 코드(예: AccessDenied)·예외 종류만 남긴다 (#77 리뷰, 텔레그램 로그와 같은 방식).
 */
public class ClipStorageException extends RuntimeException {

	public ClipStorageException(String summary) {
		super(summary);
	}

}
