package com.evenu.evenu_server.meeting;

import java.time.OffsetDateTime;
import java.util.List;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.response.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/invitations")
@Tag(name = "Invitation")
class InvitationController {

	private final InvitationService invitations;

	InvitationController(InvitationService invitations) {
		this.invitations = invitations;
	}

	@GetMapping("/{inviteCode}")
	@Operation(summary = "초대 정보 조회", description = "로그인 없이 조회할 수 있습니다.")
	@ApiResponse(responseCode = "200", description = "초대 정보 조회 성공",
			content = @Content(schema = @Schema(implementation = InvitationDetail.class)))
	@ApiResponse(responseCode = "404", description = "초대 코드가 유효하지 않거나 약속방이 삭제됨",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	ResponseEntity<InvitationDetail> detail(@PathVariable("inviteCode") String inviteCode,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		Long userId = principal == null ? null : principal.userId();
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(invitations.detail(inviteCode, userId));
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
			@JsonProperty("already_joined") @Schema(description = "현재 세션의 로그인 회원이 참여했는지 나타냅니다.")
			boolean alreadyJoined,
			@JsonProperty("can_join") @Schema(description = "현재 요청자가 신규로 참여할 수 있는지 나타냅니다.")
			boolean canJoin) {
	}
}
