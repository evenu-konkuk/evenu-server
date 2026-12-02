package com.evenu.evenu_server.meeting;

import java.util.List;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.global.response.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/meetings/{meetingId}")
class MeetingManagementController {

	private final MeetingManagementService management;

	MeetingManagementController(MeetingManagementService management) {
		this.management = management;
	}

	@PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "약속방 수정", tags = "Meeting",
			description = "방장이 보낸 필드만 수정합니다. 확정 상태에서는 이름만 수정할 수 있습니다.")
	@ApiResponse(responseCode = "204", description = "수정 완료")
	@ApiResponse(responseCode = "401", description = "로그인 필요",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "403", description = "방장이 아님",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "404", description = "약속방을 찾을 수 없음",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "현재 상태 또는 참여 인원으로 인해 수정 불가",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "410", description = "만료된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "입력값 검증 실패",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	void patch(@PathVariable("meetingId") long meetingId,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
					content = @Content(schema = @Schema(implementation = MeetingPatch.class)))
			@RequestBody JsonNode patch,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		management.patch(meetingId, hostId(principal), patch);
	}

	@DeleteMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "약속방 삭제", tags = "Meeting", description = "방장의 약속방과 참여자 출발지·닉네임을 삭제합니다.")
	@ApiResponse(responseCode = "204", description = "삭제 완료")
	@ApiResponse(responseCode = "401", description = "로그인 필요",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "403", description = "방장이 아님",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "404", description = "약속방을 찾을 수 없음",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	void delete(@PathVariable("meetingId") long meetingId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		management.delete(meetingId, hostId(principal));
	}

	@DeleteMapping("/participants/{participantId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "참여자 내보내기", tags = "Participant",
			description = "방장이 WAITING 또는 RESULT 상태에서 다른 참여자를 내보냅니다.")
	@ApiResponse(responseCode = "204", description = "내보내기 완료")
	@ApiResponse(responseCode = "401", description = "로그인 필요",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "403", description = "방장이 아님",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "404", description = "약속방 또는 해당 방의 참여자를 찾을 수 없음",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "방장 본인이거나 현재 상태에서 내보낼 수 없음",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "410", description = "만료된 약속방",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	void removeParticipant(@PathVariable("meetingId") long meetingId, @PathVariable("participantId") long participantId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		management.removeParticipant(meetingId, participantId, hostId(principal));
	}

	private static long hostId(AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		return principal.userId();
	}

	record MeetingPatch(@Schema(maxLength = 20, description = "빈 문자열이면 약속 날짜로 이름을 만듭니다.") String name,
			@Schema(minimum = "2", maximum = "10") Integer capacity,
			@JsonProperty("meeting_at") @Schema(type = "string", format = "date-time") String meetingAt,
			@ArraySchema(minItems = 1, uniqueItems = true, schema = @Schema(implementation = MeetingPurpose.class),
					arraySchema = @Schema(description = "ANY는 단독으로 선택합니다.")) List<MeetingPurpose> purposes) {
	}
}
