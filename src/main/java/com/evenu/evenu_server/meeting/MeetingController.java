package com.evenu.evenu_server.meeting;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.global.response.ErrorResponse;
import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/meetings")
@Tag(name = "Meeting")
class MeetingController {

	private final MeetingService meetings;

	MeetingController(MeetingService meetings) {
		this.meetings = meetings;
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "약속방 생성", description = "로그인한 회원이 방장이 되며 첫 참여자로 자동 등록됩니다.")
	@ApiResponse(responseCode = "201", description = "약속방 생성 완료",
			content = @Content(schema = @Schema(implementation = CreateMeetingResponse.class)))
	@ApiResponse(responseCode = "401", description = "로그인 필요",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "입력값 검증 실패",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	CreateMeetingResponse create(@RequestBody CreateMeetingRequest request,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		var meeting = meetings.create(principal.userId(), request);
		return new CreateMeetingResponse(meeting.id(), meeting.name(), meeting.status(),
				meeting.inviteCode(), "/r/" + meeting.inviteCode());
	}

	record CreateMeetingResponse(@JsonProperty("meeting_id") long meetingId, String name,
			@Schema(allowableValues = "WAITING") String status,
			@JsonProperty("invite_code") String inviteCode,
			@JsonProperty("invite_url") @Schema(description = "초대 경로 (/r/{invite_code})") String inviteUrl) {
	}
}
