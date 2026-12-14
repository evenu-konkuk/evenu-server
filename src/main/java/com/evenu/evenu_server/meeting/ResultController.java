package com.evenu.evenu_server.meeting;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

@RestController
class ResultController {
	private final ConfirmationService confirmation;
	private final MeetingEvents events;
	private final CandidateDetails details;

	ResultController(ConfirmationService confirmation, MeetingEvents events, CandidateDetails details) {
		this.confirmation = confirmation;
		this.events = events;
		this.details = details;
	}

	@GetMapping(value="/api/v1/meetings/{meetingId}/events", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
	@Operation(summary="참여자 이벤트 스트림", tags="Meeting",
			description="재연결 시 방 상세와 계산 상태를 다시 조회합니다. 서버는 15초마다 heartbeat 주석을 보냅니다.")
	ResponseEntity<SseEmitter> events(@PathVariable("meetingId") long room,
			@Parameter(hidden=true) @AuthenticationPrincipal AuthenticatedUser user,
			@Parameter(hidden=true) @CookieValue(name=GuestIdentity.COOKIE_NAME, required=false) String guest) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no")
				.body(events.subscribe(room, id(user), GuestIdentity.hash(guest)));
	}

	@PostMapping(path="/api/v1/meetings/{meetingId}/confirmation", consumes=MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary="추천 장소 확정", tags="Meeting")
	ConfirmationService.Confirmed confirm(@PathVariable("meetingId") long room, @RequestBody Selection selection,
			@Parameter(hidden=true) @AuthenticationPrincipal AuthenticatedUser user) {
		if (selection.candidateId() == null || selection.candidateId().isBlank()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST);
		}
		return confirmation.confirm(room, host(user), selection.candidateId());
	}

	@DeleteMapping("/api/v1/meetings/{meetingId}/confirmation")
	@Operation(summary="장소 확정 취소", tags="Meeting", description="취소된 공유 링크는 404입니다.")
	ConfirmationService.Cancelled cancel(@PathVariable("meetingId") long room,
			@Parameter(hidden=true) @AuthenticationPrincipal AuthenticatedUser user) {
		return confirmation.cancel(room, host(user));
	}

	@GetMapping("/api/v1/public/results/{shareCode}")
	@Operation(summary="공개 확정 결과 조회", tags="Meeting",
			description="취소·삭제된 공유 링크는 404, 만료된 링크는 410을 반환합니다.")
	ResponseEntity<ConfirmationService.PublicResult> shared(@PathVariable("shareCode") String code) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(confirmation.shared(code));
	}

	@GetMapping("/api/v1/meetings/{meetingId}/recommendations/{candidateId}/routes")
	@Operation(summary="참여자별 경로 상세 조회", tags="Calculation",
			description="응답의 time_basis가 경로 시간 기준입니다. 요청에서 생략하면 저장된 계산 기준을 사용합니다. UNSCHEDULED는 일반 경로 예상 소요시간이며 약속 도착 시각, 대기시간, 권장 출발 시각이 없습니다. 카카오 응답에 도보 단계가 없으면 walking_time_min은 null입니다. unclassified_time_min은 카카오 총 시간에서 단계 시간 합을 초 단위로 뺀 뒤 0 이상으로 제한하고 소수 둘째 자리 분 단위로 반올림한 정보 미제공 시간입니다. 예시 A는 총 33.10분, 지하철 19분, 미분류 14.10분이며 예시 B는 총 36.60분, 지하철 18분, 미분류 18.60분입니다. UNSCHEDULED 결과에 ARRIVE_BY를 요청하면 422를 반환합니다.")
	JsonNode routes(@PathVariable("meetingId") long room, @PathVariable("candidateId") String candidate,
			@RequestParam(name="time_basis", required=false) RouteTimeBasis timeBasis,
			@Parameter(hidden=true) @AuthenticationPrincipal AuthenticatedUser user,
			@Parameter(hidden=true) @CookieValue(name=GuestIdentity.COOKIE_NAME, required=false) String guest) {
		return details.routes(room, candidate, id(user), GuestIdentity.hash(guest), timeBasis);
	}

	@GetMapping("/api/v1/meetings/{meetingId}/recommendations/{candidateId}/nearby")
	@Operation(summary="추천 후보 주변 장소", tags="Place",
			description="정렬은 DISTANCE 또는 ACCURACY, 페이지는 1~45, 크기는 1~15입니다. 도보시간은 null입니다.")
	JsonNode nearby(@PathVariable("meetingId") long room, @PathVariable("candidateId") String candidate,
			@RequestParam(name="category", required=false) String category, @RequestParam(name="sort", defaultValue="DISTANCE") String sort,
			@RequestParam(name="page", defaultValue="1") int page, @RequestParam(name="size", defaultValue="15") int size,
			@Parameter(hidden=true) @AuthenticationPrincipal AuthenticatedUser user,
			@Parameter(hidden=true) @CookieValue(name=GuestIdentity.COOKIE_NAME, required=false) String guest) {
		return details.nearby(room, candidate, id(user), GuestIdentity.hash(guest), category, sort, page, size);
	}

	private static Long id(AuthenticatedUser user) {
		return user == null ? null : user.userId();
	}

	private static long host(AuthenticatedUser user) {
		if (user == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
		return user.userId();
	}

	record Selection(@JsonProperty("candidate_id") String candidateId) {}
}
