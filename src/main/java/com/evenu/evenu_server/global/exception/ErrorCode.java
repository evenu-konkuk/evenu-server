package com.evenu.evenu_server.global.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
	INVALID_REQUEST(HttpStatus.UNPROCESSABLE_CONTENT, "잘못된 요청입니다."),
	INVALID_EMAIL_FORMAT(HttpStatus.UNPROCESSABLE_CONTENT, "이메일 형식이 올바르지 않습니다."),
	EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 가입한 이메일입니다."),
	INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
	ACCOUNT_LOCKED(HttpStatus.TOO_MANY_REQUESTS, "로그인 시도 횟수를 초과했습니다. 10분 후 다시 시도해 주세요."),
	UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
	MEETING_NOT_FOUND(HttpStatus.NOT_FOUND, "약속방을 찾을 수 없습니다."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "해당 약속방의 참여자만 조회할 수 있습니다."),
	MEETING_FULL(HttpStatus.CONFLICT, "약속방 정원이 찼습니다."),
	MEETING_ALREADY_CONFIRMED(HttpStatus.CONFLICT, "이미 장소가 확정된 약속입니다."),
	MEETING_EXPIRED(HttpStatus.GONE, "만료된 약속입니다."),
	INVALID_MEETING_STATE(HttpStatus.CONFLICT, "현재 상태에서는 약속에 참여할 수 없습니다."),
	DUPLICATE_NICKNAME(HttpStatus.CONFLICT, "약속방에서 이미 사용 중인 닉네임입니다."),
	ORIGIN_NOT_FOUND(HttpStatus.NOT_FOUND, "출발지를 찾을 수 없습니다."),
	DUPLICATE_ORIGIN_LABEL(HttpStatus.CONFLICT, "이미 등록된 출발지 라벨입니다."),
	CAPACITY_BELOW_PARTICIPANT_COUNT(HttpStatus.CONFLICT, "정원은 현재 참여 인원보다 작을 수 없습니다."),
	PARTICIPANT_NOT_FOUND(HttpStatus.NOT_FOUND, "해당 약속방의 참여자를 찾을 수 없습니다."),
	CANNOT_REMOVE_HOST(HttpStatus.CONFLICT, "방장은 내보낼 수 없습니다."),
	INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다.");

	private final HttpStatus status;
	private final String message;

	ErrorCode(HttpStatus status, String message) {
		this.status = status;
		this.message = message;
	}

	public HttpStatus status() {
		return status;
	}

	public String message() {
		return message;
	}
}
