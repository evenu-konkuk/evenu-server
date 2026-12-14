package com.evenu.evenu_server.meeting;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/members/me/meetings")
class MemberMeetingController {

	private final JdbcTemplate jdbc;
	private final MeetingLifecycle lifecycle;

	MemberMeetingController(JdbcTemplate jdbc, MeetingLifecycle lifecycle) {
		this.jdbc = jdbc;
		this.lifecycle = lifecycle;
	}

	@GetMapping
	@Operation(summary = "내 약속 목록", tags = "Meeting",
			description = "예정 약속은 약속 시각 오름차순, 지난 약속은 내림차순입니다. 만료되지 않은 예정 항목에는 저장된 invite_code를 반환합니다. 만료 항목의 ID와 인원은 생략합니다.")
	MeetingList list(@RequestParam(name = "type", required = false)
			@Parameter(required = true, schema = @Schema(allowableValues = {"UPCOMING", "PAST"})) String type,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		boolean upcoming;
		if ("UPCOMING".equals(type)) {
			upcoming = true;
		} else if ("PAST".equals(type)) {
			upcoming = false;
		} else {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "type은 UPCOMING 또는 PAST여야 합니다.");
		}
		long userId = principal.userId();
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		String timeCondition = upcoming ? "m.meeting_at > ? ORDER BY m.meeting_at ASC, m.id"
				: "m.meeting_at <= ? ORDER BY m.meeting_at DESC, m.id";
		List<MeetingItem> meetings = jdbc.query("""
				SELECT m.id, m.name, m.meeting_at, m.status, m.confirmed_place_name, m.invite_code,
				       (SELECT COUNT(*) FROM meeting_participants p WHERE p.meeting_id = m.id) AS participant_count
				FROM meetings m
				WHERE m.status <> 'DELETED'
				  AND (m.host_user_id = ? OR EXISTS (SELECT 1 FROM meeting_participants p
				      WHERE p.meeting_id = m.id AND p.user_id = ?))
				  AND
				""" + timeCondition, (row, index) -> {
			Instant meetingAt = row.getObject("meeting_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
			var status = lifecycle.statusAt(row.getString("status"), meetingAt, now);
			boolean archived = status == MeetingStatus.EXPIRED;
			return new MeetingItem(archived ? null : row.getLong("id"), row.getString("name"),
					lifecycle.displayTime(meetingAt), archived ? null : row.getInt("participant_count"),
					status, row.getString("confirmed_place_name"), upcoming && !archived ? row.getString("invite_code") : null);
		}, userId, userId, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
		return new MeetingList(meetings);
	}

	record MeetingList(List<MeetingItem> meetings) {
	}

	record MeetingItem(
			@JsonProperty("meeting_id") @JsonInclude(JsonInclude.Include.NON_NULL) Long meetingId, String name,
			@JsonProperty("meeting_at") OffsetDateTime meetingAt,
			@JsonProperty("participant_count") @JsonInclude(JsonInclude.Include.NON_NULL) Integer participantCount,
			MeetingStatus status,
			@JsonProperty("confirmed_place_name") @JsonInclude(JsonInclude.Include.ALWAYS) String confirmedPlaceName,
			@JsonProperty("invite_code") @JsonInclude(JsonInclude.Include.NON_NULL)
			@Schema(description = "만료되지 않은 UPCOMING 항목의 기존 초대 코드") String inviteCode) {
	}
}
