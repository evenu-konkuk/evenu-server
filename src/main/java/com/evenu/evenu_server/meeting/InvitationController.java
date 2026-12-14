package com.evenu.evenu_server.meeting;

import java.time.OffsetDateTime;
import java.util.List;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.global.response.ErrorResponse;
import com.evenu.evenu_server.meeting.ParticipantService.JoinedParticipant;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/invitations")
@Tag(name = "Invitation")
class InvitationController {

	private final InvitationService invitations;
	private final ParticipantService participants;

	InvitationController(InvitationService invitations, ParticipantService participants) {
		this.invitations = invitations;
		this.participants = participants;
	}

	@GetMapping("/{inviteCode}")
	@Operation(summary = "초대 정보 조회", description = "로그인 없이 참여자 라벨, 닉네임, 출발지 입력 상태를 조회할 수 있습니다. 만료된 약속의 참여자 배열은 비어 있습니다.")
	@ApiResponse(responseCode = "200", description = "초대 정보 조회 성공",
			content = @Content(schema = @Schema(implementation = InvitationDetail.class)))
	@ApiResponse(responseCode = "404", description = "초대 코드가 유효하지 않거나 약속방이 삭제됨",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	ResponseEntity<InvitationDetail> detail(@PathVariable("inviteCode") String inviteCode,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		Long userId = principal == null ? null : principal.userId();
		String guestHash = GuestIdentity.hash(guestToken);
		var detail = invitations.detail(inviteCode, userId, guestHash);
		var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
		if (userId == null && guestHash == null && detail.canJoin()) {
			response.header(HttpHeaders.SET_COOKIE, GuestIdentity.cookie(GuestIdentity.issue()));
		}
		return response.body(detail);
	}

	@PostMapping(path = "/{inviteCode}/participants/guest", consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "비회원 참여", description = "초대 조회와 참여 요청에 동일한 브라우저 쿠키를 사용합니다.")
	@ApiResponse(responseCode = "201", description = "참여 완료 또는 기존 참여 반환",
			content = @Content(schema = @Schema(implementation = JoinedParticipant.class)))
	@ApiResponse(responseCode = "404", description = "유효하지 않은 초대 코드",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "정원 초과, 참여 불가 상태 또는 닉네임 중복",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "410", description = "만료된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "유효하지 않은 닉네임",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	ResponseEntity<JoinedParticipant> joinGuest(@PathVariable("inviteCode") String inviteCode,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken,
			@RequestBody GuestJoinRequest request) {
		String guestHash = GuestIdentity.hash(guestToken);
		if (guestHash == null) {
			guestToken = GuestIdentity.issue();
			guestHash = GuestIdentity.hash(guestToken);
		}
		var joined = participants.joinGuest(inviteCode, guestHash, request.nickname());
		return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
				.header(HttpHeaders.SET_COOKIE, GuestIdentity.cookie(guestToken)).body(joined);
	}

	@PostMapping("/{inviteCode}/participants/user")
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "로그인 회원 참여")
	@ApiResponse(responseCode = "201", description = "참여 완료 또는 기존 참여 반환",
			content = @Content(schema = @Schema(implementation = MemberJoinResponse.class)))
	@ApiResponse(responseCode = "401", description = "로그인 필요",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "404", description = "유효하지 않은 초대 코드",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "정원 초과, 참여 불가 상태 또는 닉네임 중복",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "410", description = "만료된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	MemberJoinResponse joinMember(@PathVariable("inviteCode") String inviteCode,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		var joined = participants.joinMember(inviteCode, principal.userId());
		return new MemberJoinResponse(joined.meetingId(), joined.participantId(), joined.nickname(), joined.defaultOriginApplied());
	}

	record GuestJoinRequest(@Schema(minLength = 2, maxLength = 10, requiredMode = Schema.RequiredMode.REQUIRED)
			String nickname) {
	}

	record MemberJoinResponse(@JsonProperty("meeting_id") long meetingId,
			@JsonProperty("participant_id") long participantId, String nickname,
			@JsonProperty("default_origin_applied") boolean defaultOriginApplied) {
	}

	record InvitationDetail(
			@JsonProperty("meeting_id") long meetingId,
			@JsonProperty("meeting_name") String meetingName,
			@JsonProperty("host_nickname") String hostNickname,
			@JsonProperty("meeting_at") @Schema(example = "2026-11-06T19:00:00+09:00") OffsetDateTime meetingAt,
			List<MeetingPurpose> purposes,
			@JsonProperty("participant_count") int participantCount,
			int capacity,
			MeetingStatus status,
			@JsonProperty("already_joined") @Schema(description = "현재 로그인 세션 또는 비회원 쿠키로 확인한 참여 여부입니다.")
			boolean alreadyJoined,
			@JsonProperty("can_join") @Schema(description = "현재 요청자가 신규로 참여할 수 있는지 나타냅니다.")
			boolean canJoin, List<InvitationParticipant> participants) {
	}
	record InvitationParticipant(String label, String nickname, @JsonProperty("origin_status") String originStatus) {
	}
}
