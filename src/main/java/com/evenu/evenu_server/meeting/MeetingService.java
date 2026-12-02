package com.evenu.evenu_server.meeting;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.user.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
class MeetingService {

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final String WAITING = "WAITING";

	private final UserRepository users;
	private final JdbcTemplate jdbc;
	private final SimpleJdbcInsert meetingInsert;
	private final ParticipantOriginStore origins;

	MeetingService(UserRepository users, JdbcTemplate jdbc, ParticipantOriginStore origins) {
		this.users = users;
		this.jdbc = jdbc;
		this.origins = origins;
		this.meetingInsert = new SimpleJdbcInsert(jdbc).withTableName("meetings").usingGeneratedKeyColumns("id")
				.usingColumns("host_user_id", "name", "capacity", "meeting_at", "status", "invite_code");
	}

	@Transactional
	public CreatedMeeting create(long userId, CreateMeetingRequest request) {
		var host = users.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		OffsetDateTime scheduled = validateMeetingAt(request.meetingAt());
		String name = meetingName(request.name(), scheduled);
		int capacity = validateCapacity(request.capacity());
		Set<MeetingPurpose> purposes = validatePurposes(request.purposes());
		LocalDateTime meetingAtUtc = LocalDateTime.ofInstant(scheduled.toInstant(), ZoneOffset.UTC)
				.truncatedTo(ChronoUnit.MICROS);
		String inviteCode = inviteCode();

		long meetingId = meetingInsert.executeAndReturnKey(Map.of(
				"host_user_id", host.getId(), "name", name, "capacity", capacity, "meeting_at", meetingAtUtc,
				"status", WAITING, "invite_code", inviteCode)).longValue();
		for (MeetingPurpose purpose : purposes) {
			jdbc.update("INSERT INTO meeting_purposes (meeting_id, purpose) VALUES (?, ?)", meetingId, purpose.name());
		}
		jdbc.update("""
				INSERT INTO meeting_participants (meeting_id, user_id, label, nickname, origin_status)
				VALUES (?, ?, 'A', ?, 'PENDING')
				""", meetingId, host.getId(), host.getNickname());
		origins.copyDefault(meetingId, host.getId());
		return new CreatedMeeting(meetingId, name, WAITING, inviteCode);
	}

	private static OffsetDateTime validateMeetingAt(String input) {
		if (input == null) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 시각을 입력해야 합니다.");
		}
		OffsetDateTime scheduled;
		try {
			scheduled = OffsetDateTime.parse(input);
		} catch (DateTimeParseException exception) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 시각은 오프셋을 포함한 ISO 8601 형식이어야 합니다.");
		}
		if (!scheduled.toInstant().isAfter(Instant.now())) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 시각은 현재 시각 이후여야 합니다.");
		}
		if (scheduled.withOffsetSameInstant(ZoneOffset.UTC).getYear() > 9999) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 시각이 저장할 수 있는 범위를 벗어났습니다.");
		}
		return scheduled;
	}

	private static String meetingName(String input, OffsetDateTime date) {
		String name = input == null ? "" : input.strip();
		if (name.codePointCount(0, name.length()) > 20) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 이름은 최대 20자여야 합니다.");
		}
		if (name.isEmpty()) {
			return "%d월 %d일 약속".formatted(date.getMonthValue(), date.getDayOfMonth());
		}
		return name;
	}

	private static int validateCapacity(JsonNode input) {
		if (input == null || !input.isIntegralNumber() || !input.canConvertToInt()
				|| input.intValue() < 2 || input.intValue() > 10) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "참여 인원은 2~10명이어야 합니다.");
		}
		return input.intValue();
	}

	private static Set<MeetingPurpose> validatePurposes(List<String> input) {
		if (input == null || input.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 목적을 하나 이상 선택해야 합니다.");
		}
		Set<MeetingPurpose> purposes = EnumSet.noneOf(MeetingPurpose.class);
		for (String value : input) {
			if (value == null) {
				throw new BusinessException(ErrorCode.INVALID_REQUEST, "유효한 약속 목적을 선택해야 합니다.");
			}
			try {
				purposes.add(MeetingPurpose.valueOf(value));
			} catch (IllegalArgumentException exception) {
				throw new BusinessException(ErrorCode.INVALID_REQUEST, "유효한 약속 목적을 선택해야 합니다.");
			}
		}
		if (purposes.contains(MeetingPurpose.ANY) && input.size() != 1) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "ANY는 단독으로 선택해야 합니다.");
		}
		if (purposes.size() != input.size()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "같은 약속 목적을 중복 선택할 수 없습니다.");
		}
		return purposes;
	}

	private static String inviteCode() {
		byte[] bytes = new byte[16];
		RANDOM.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	record CreatedMeeting(long id, String name, String status, String inviteCode) {
	}
}
