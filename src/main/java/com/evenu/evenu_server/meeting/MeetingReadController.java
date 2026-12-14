package com.evenu.evenu_server.meeting;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.response.ErrorResponse;
import com.evenu.evenu_server.meeting.ParticipantService.MeetingDetail;
import com.evenu.evenu_server.meeting.ParticipantService.OriginUpdated;
import com.evenu.evenu_server.meeting.ParticipantService.ParticipantSummary;
import com.evenu.evenu_server.origin.OriginLocation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/meetings/{meetingId}")
class MeetingReadController {

	private final ParticipantService participants;

	MeetingReadController(ParticipantService participants) {
		this.participants = participants;
	}

	@GetMapping
	@Operation(summary = "약속방 상세 조회", tags = "Meeting",
			description = "해당 약속방 참여자에게 저장된 초대 코드 invite_code를 반환합니다.")
	@ApiResponse(responseCode = "200", description = "약속방 상세 조회 성공",
			content = @Content(schema = @Schema(implementation = MeetingDetail.class)))
	@ApiResponse(responseCode = "403", description = "해당 약속방의 참여자가 아님",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "404", description = "존재하지 않거나 삭제된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "410", description = "만료된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	ResponseEntity<MeetingDetail> detail(@PathVariable("meetingId") long meetingId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(participants.detail(meetingId, principal == null ? null : principal.userId(),
						GuestIdentity.hash(guestToken)));
	}

	@GetMapping("/participants")
	@Operation(summary = "약속방 참여 현황 조회", tags = "Participant")
	@ApiResponse(responseCode = "200", description = "참여 현황 조회 성공",
			content = @Content(schema = @Schema(implementation = ParticipantSummary.class)))
	@ApiResponse(responseCode = "403", description = "해당 약속방의 참여자가 아님",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "404", description = "존재하지 않거나 삭제된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "410", description = "만료된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	ResponseEntity<ParticipantSummary> participants(@PathVariable("meetingId") long meetingId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(participants.participants(meetingId, principal == null ? null : principal.userId(),
						GuestIdentity.hash(guestToken)));
	}

	@GetMapping("/participants/me/origin")
	@Operation(summary = "본인 출발지 조회", tags = "Participant")
	@ApiResponse(responseCode = "404", description = "약속방 또는 본인의 출발지가 없음",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	ResponseEntity<OriginLocation> ownOrigin(@PathVariable("meetingId") long meetingId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(participants.ownOrigin(meetingId, principal == null ? null : principal.userId(),
						GuestIdentity.hash(guestToken)));
	}

	@PutMapping(path = "/participants/me/origin", consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "본인 출발지 저장", tags = "Participant",
			description = "WAITING과 RESULT에서 수정할 수 있습니다. RESULT의 변경은 재계산 필요 상태로 표시합니다.")
	OriginUpdated updateOrigin(@PathVariable("meetingId") long meetingId, @RequestBody OriginLocation origin,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		return participants.updateOrigin(meetingId, principal == null ? null : principal.userId(),
				GuestIdentity.hash(guestToken), origin);
	}
}
