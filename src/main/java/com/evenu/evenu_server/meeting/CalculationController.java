package com.evenu.evenu_server.meeting;

import java.math.BigDecimal;
import java.util.List;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.global.response.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/meetings/{meetingId}")
class CalculationController {

	private final CalculationService calculations;

	CalculationController(CalculationService calculations) {
		this.calculations = calculations;
	}

	@PostMapping(path = "/calculations", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.ACCEPTED)
	@Operation(summary = "추천 계산 시작", tags = "Calculation", description = "방장만 시작할 수 있습니다.")
	CalculationService.Started start(@PathVariable("meetingId") long meetingId, @RequestBody StartRequest request,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		if (request.excludeIncompleteParticipants() == null) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "미입력 참여자 제외 여부를 입력해야 합니다.");
		}
		return calculations.start(meetingId, principal.userId(), request.excludeIncompleteParticipants());
	}

	@GetMapping("/calculations/{calculationId}")
	@Operation(summary = "추천 계산 상태 조회", tags = "Calculation")
	CalculationService.Progress progress(@PathVariable("meetingId") long meetingId,
			@PathVariable("calculationId") String calculationId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		return calculations.progress(meetingId, calculationId, principal == null ? null : principal.userId(),
				GuestIdentity.hash(guestToken));
	}

	@GetMapping("/recommendations")
	@Operation(summary = "최신 추천 결과 조회", tags = "Calculation",
			description = "계산 중에는 CALCULATION_IN_PROGRESS, 입력 변경 후에는 RECOMMENDATIONS_STALE로 409를 반환합니다. 최신 계산 결과가 없으면 404입니다.")
	@ApiResponse(responseCode = "200", description = "최신 추천 결과",
			content = @Content(schema = @Schema(implementation = RecommendationResult.class)))
	@ApiResponse(responseCode = "404", description = "결과가 없음",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "계산 중 또는 현재 입력이 변경됨",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	JsonNode recommendations(@PathVariable("meetingId") long meetingId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) @CookieValue(name = GuestIdentity.COOKIE_NAME, required = false) String guestToken) {
		return calculations.recommendations(meetingId, principal == null ? null : principal.userId(), GuestIdentity.hash(guestToken));
	}

	record StartRequest(@JsonProperty("exclude_incomplete_participants")
			@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Boolean excludeIncompleteParticipants) {
	}

	record RecommendationResult(@JsonProperty("meeting_id") long meetingId,
			@JsonProperty("calculation_id") String calculationId, String status,
			@JsonProperty("time_basis") @Schema(description = "UNSCHEDULED는 약속 도착 시각과 무관한 일반 경로의 예상 소요시간입니다.")
			RouteTimeBasis timeBasis,
			@JsonProperty("algorithm_version") String algorithmVersion,
			@JsonProperty("weights_version") String weightsVersion, List<Recommendation> recommendations) {
	}

	record Recommendation(int rank, @JsonProperty("candidate_id") String candidateId,
			@JsonProperty("place_name") String placeName, @JsonProperty("hub_type") String hubType,
			BigDecimal lat, BigDecimal lng, @JsonProperty("transit_lines") List<String> transitLines,
			@JsonProperty("label_type") String labelType, String label, Metrics metrics,
			@JsonProperty("participant_times") List<ParticipantTime> participantTimes, String reason,
			@JsonProperty("reason_source") String reasonSource) {
	}

	record Metrics(@JsonProperty("avg_total_time_min") BigDecimal averageTotalTime,
			@JsonProperty("max_gap_min") BigDecimal maxGap,
			@JsonProperty("avg_transfer_count") BigDecimal averageTransferCount) {
	}

	record ParticipantTime(@JsonProperty("participant_id") long participantId, String label,
			@JsonProperty("total_time_min") BigDecimal totalTime,
			@JsonProperty("perceived_time_min") BigDecimal perceivedTime) {
	}
}
