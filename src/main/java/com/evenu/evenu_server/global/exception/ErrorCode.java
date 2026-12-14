package com.evenu.evenu_server.global.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
	INVALID_REQUEST(HttpStatus.UNPROCESSABLE_CONTENT, "잘못된 요청입니다."),
	INVALID_EMAIL_FORMAT(HttpStatus.UNPROCESSABLE_CONTENT, "이메일 형식이 올바르지 않습니다."),
	EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 가입한 이메일입니다."),
	INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
	ACCOUNT_LOCKED(HttpStatus.TOO_MANY_REQUESTS, "로그인 시도 횟수를 초과했습니다. 10분 후 다시 시도해 주세요."),
	KAKAO_SIGNUP_SESSION_REQUIRED(HttpStatus.UNAUTHORIZED, "카카오 인증을 다시 시작해 주세요."),
	KAKAO_SIGNUP_ALREADY_COMPLETED(HttpStatus.CONFLICT, "이미 가입이 완료되었습니다. 카카오 로그인을 다시 시작해 주세요."),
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
	NOT_ENOUGH_PARTICIPANTS(HttpStatus.CONFLICT, "출발지 입력 완료 참여자가 두 명 이상 필요합니다."),
	INCOMPLETE_PARTICIPANTS(HttpStatus.CONFLICT, "미입력 참여자 제외 동의가 필요합니다."),
	CALCULATION_IN_PROGRESS(HttpStatus.CONFLICT, "추천 계산이 진행 중입니다."),
	CALCULATION_NOT_FOUND(HttpStatus.NOT_FOUND, "추천 계산을 찾을 수 없습니다."),
	CALCULATION_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "추천 계산 제한 시간이 지났습니다."),
	CALCULATION_SUPERSEDED(HttpStatus.CONFLICT, "이 계산은 더 최근의 계산으로 대체됐습니다."),
	RECOMMENDATIONS_NOT_FOUND(HttpStatus.NOT_FOUND, "현재 추천 결과가 없습니다."),
	RECOMMENDATIONS_STALE(HttpStatus.CONFLICT, "현재 입력이 변경되어 다시 계산해야 합니다."),
	NO_AVAILABLE_CANDIDATE(HttpStatus.UNPROCESSABLE_CONTENT, "계산 가능한 후보 장소가 없습니다."),
	NO_CANDIDATES(HttpStatus.UNPROCESSABLE_CONTENT, "AI가 선택한 후보 장소가 없습니다."),
	AI_AUTHENTICATION_FAILED(HttpStatus.BAD_GATEWAY, "AI 서버 인증에 실패했습니다."),
	AI_CONNECTION_FAILED(HttpStatus.BAD_GATEWAY, "AI 서버에 연결할 수 없습니다."),
	AI_SERVER_ERROR(HttpStatus.BAD_GATEWAY, "AI 서버를 호출할 수 없습니다."),
	AI_SERVER_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "AI 서버 응답 시간이 초과되었습니다."),
	INVALID_AI_RESPONSE(HttpStatus.BAD_GATEWAY, "AI 서버의 응답이 올바르지 않습니다."),
	KAKAO_TRANSIT_API_ERROR(HttpStatus.BAD_GATEWAY, "카카오맵 대중교통 경로 조회에 실패했습니다."),
	KAKAO_TRANSIT_AUTHENTICATION_FAILED(HttpStatus.BAD_GATEWAY, "카카오맵 대중교통 API 인증에 실패했습니다."),
	KAKAO_TRANSIT_QUOTA_EXCEEDED(HttpStatus.SERVICE_UNAVAILABLE, "카카오맵 대중교통 API 호출 한도를 초과했습니다."),
	ROUTE_SCORING_UNSUPPORTED(HttpStatus.SERVICE_UNAVAILABLE, "카카오맵 대중교통 경로는 도착 시각과 대기시간을 제공하지 않아 추천을 계산할 수 없습니다."),
	AI_UNSCHEDULED_REQUEST_REJECTED(HttpStatus.BAD_GATEWAY, "AI 서버가 일반 경로 추천 요청을 거부했습니다."),
	ROUTE_API_ERROR(HttpStatus.BAD_GATEWAY, "도착 시각 기준 경로 조회에 실패했습니다."),
	ROUTE_API_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "경로 조회 응답 시간이 초과되었습니다."),
	ROUTE_PROVIDER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "선택한 추천 경로 제공자가 설정되지 않았습니다."),
	PLACE_API_ERROR(HttpStatus.BAD_GATEWAY, "장소 검색에 실패했습니다."),
	PLACE_API_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "장소 검색 응답 시간이 초과되었습니다."),
	CANDIDATE_NOT_FOUND(HttpStatus.NOT_FOUND, "최신 결과에서 후보를 찾을 수 없습니다."),
	SHARE_NOT_FOUND(HttpStatus.NOT_FOUND, "공유 결과를 찾을 수 없습니다."),
	ROUTE_DETAIL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "도착 시각 기준 경로 상세를 제공할 수 없습니다."),
	PASSWORD_CHANGE_UNAVAILABLE(HttpStatus.FORBIDDEN, "이메일 로그인 세션에서만 비밀번호를 변경할 수 있습니다."),
	CURRENT_PASSWORD_INCORRECT(HttpStatus.UNAUTHORIZED, "현재 비밀번호가 올바르지 않습니다."),
	INVALID_NEW_PASSWORD(HttpStatus.UNPROCESSABLE_CONTENT, "새 비밀번호는 영문과 숫자를 포함해 8자 이상이어야 합니다."),
	PASSWORD_CONFIRM_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "새 비밀번호 확인이 일치하지 않습니다."),
	ACCOUNT_REAUTHENTICATION_REQUIRED(HttpStatus.FORBIDDEN, "카카오 탈퇴에는 별도의 카카오 재인증이 필요합니다."),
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
