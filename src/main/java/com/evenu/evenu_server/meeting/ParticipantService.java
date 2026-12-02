package com.evenu.evenu_server.meeting;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.user.UserRepository;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ParticipantService {

	private static final String ROOM_COLUMNS = "SELECT id, host_user_id, name, capacity, meeting_at, status FROM meetings";
	private final JdbcTemplate jdbc;
	private final UserRepository users;
	private final MeetingLifecycle lifecycle;
	private final SimpleJdbcInsert participantInsert;

	ParticipantService(JdbcTemplate jdbc, UserRepository users, MeetingLifecycle lifecycle) {
		this.jdbc = jdbc;
		this.users = users;
		this.lifecycle = lifecycle;
		this.participantInsert = new SimpleJdbcInsert(jdbc).withTableName("meeting_participants")
				.usingGeneratedKeyColumns("id")
				.usingColumns("meeting_id", "user_id", "guest_token_hash", "label", "nickname", "origin_status");
	}

	@Transactional
	public JoinedParticipant joinGuest(String code, String guestHash, String nickname) {
		var room = lockRoom(code);
		var existing = findExisting(room.id(), null, guestHash);
		if (existing != null) {
			return existing;
		}
		String name = nickname == null ? "" : nickname.strip();
		int length = name.codePointCount(0, name.length());
		if (length < 2 || length > 10) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "닉네임은 2~10자여야 합니다.");
		}
		return addParticipant(room, null, guestHash, name);
	}

	@Transactional
	public JoinedParticipant joinMember(String code, long userId) {
		var room = lockRoom(code);
		var existing = findExisting(room.id(), userId, null);
		if (existing != null) {
			return existing;
		}
		var user = users.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		return addParticipant(room, userId, null, user.getNickname());
	}

	@Transactional(readOnly = true)
	public MeetingDetail detail(long meetingId, Long userId, String guestHash) {
		var room = requireParticipant(meetingId, userId, guestHash);
		var summary = summarize(room);
		var purposes = jdbc.queryForList("""
				SELECT purpose FROM meeting_purposes WHERE meeting_id = ? ORDER BY purpose
				""", String.class, meetingId).stream().map(MeetingPurpose::valueOf).toList();
		long hostParticipantId = summary.participants().stream().filter(ParticipantView::host)
				.findFirst().orElseThrow().participantId();
		return new MeetingDetail(room.id(), room.name(), lifecycle.displayTime(room.meetingAt()), purposes, room.capacity(),
				room.status(), hostParticipantId, summary.participantCount(), summary.originCompletedCount(), false,
				summary.participants());
	}

	@Transactional(readOnly = true)
	public ParticipantSummary participants(long meetingId, Long userId, String guestHash) {
		return summarize(requireParticipant(meetingId, userId, guestHash));
	}

	private Room lockRoom(String code) {
		return jdbc.query("""
				SELECT id, host_user_id, name, capacity, meeting_at, status, invite_code
				FROM meetings WHERE invite_code = ? AND status <> 'DELETED' FOR UPDATE
				""", rows -> {
			if (!rows.next() || !code.equals(rows.getString("invite_code"))) {
				throw new BusinessException(ErrorCode.MEETING_NOT_FOUND);
			}
			return activeRoom(readRoom(rows));
		}, code);
	}

	private Room requireParticipant(long meetingId, Long userId, String guestHash) {
		var room = jdbc.query(ROOM_COLUMNS + " WHERE id = ? AND status <> 'DELETED'", rows -> {
			if (!rows.next()) {
				throw new BusinessException(ErrorCode.MEETING_NOT_FOUND);
			}
			return readRoom(rows);
		}, meetingId);
		if (findExisting(room.id(), userId, guestHash) == null) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		return activeRoom(room);
	}

	private Room activeRoom(Room room) {
		if (room.status() == MeetingStatus.EXPIRED) {
			throw new BusinessException(ErrorCode.MEETING_EXPIRED);
		}
		return room;
	}

	private Room readRoom(ResultSet rows) throws SQLException {
		Instant meetingAt = rows.getObject("meeting_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
		return new Room(rows.getLong("id"), rows.getLong("host_user_id"), rows.getString("name"),
				rows.getInt("capacity"), meetingAt, lifecycle.statusAt(rows.getString("status"), meetingAt));
	}

	private JoinedParticipant findExisting(long meetingId, Long userId, String guestHash) {
		return jdbc.query("""
				SELECT id, nickname FROM meeting_participants
				WHERE meeting_id = ? AND (user_id = ? OR guest_token_hash = ?)
				ORDER BY id LIMIT 1
				""", rows -> {
			return rows.next() ? new JoinedParticipant(meetingId, rows.getLong("id"), rows.getString("nickname")) : null;
		}, meetingId, new SqlParameterValue(Types.BIGINT, userId), new SqlParameterValue(Types.CHAR, guestHash));
	}

	private JoinedParticipant addParticipant(Room room, Long userId, String guestHash, String nickname) {
		if (!room.status().acceptsNewParticipants()) {
			var code = room.status() == MeetingStatus.CONFIRMED
					? ErrorCode.MEETING_ALREADY_CONFIRMED : ErrorCode.INVALID_MEETING_STATE;
			throw new BusinessException(code);
		}
		List<String> labels = jdbc.queryForList("SELECT label FROM meeting_participants WHERE meeting_id = ?",
				String.class, room.id());
		if (labels.size() >= room.capacity()) {
			throw new BusinessException(ErrorCode.MEETING_FULL);
		}
		if (Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM meeting_participants WHERE meeting_id = ? AND LOWER(nickname) = LOWER(?))
				""", Boolean.class, room.id(), nickname))) {
			throw new BusinessException(ErrorCode.DUPLICATE_NICKNAME);
		}
		String label = IntStream.rangeClosed('A', 'J').mapToObj(ch -> String.valueOf((char) ch))
				.filter(candidate -> !labels.contains(candidate)).findFirst().orElseThrow();
		long id = participantInsert.executeAndReturnKey(Map.of(
				"meeting_id", room.id(), "user_id", new SqlParameterValue(Types.BIGINT, userId),
				"guest_token_hash", new SqlParameterValue(Types.CHAR, guestHash), "label", label, "nickname", nickname,
				"origin_status", "PENDING")).longValue();
		return new JoinedParticipant(room.id(), id, nickname);
	}

	private ParticipantSummary summarize(Room room) {
		var participants = jdbc.query("""
				SELECT id, user_id, label, nickname, origin_status
				FROM meeting_participants WHERE meeting_id = ? ORDER BY label
				""", (row, index) -> new ParticipantView(row.getLong("id"), row.getString("label"),
				row.getString("nickname"), Objects.equals(row.getObject("user_id", Long.class), room.hostUserId()),
				row.getString("origin_status")), room.id());
		int completed = (int) participants.stream().filter(view -> "COMPLETED".equals(view.originStatus())).count();
		return new ParticipantSummary(room.capacity(), participants.size(), completed, participants);
	}

	private record Room(long id, long hostUserId, String name, int capacity, Instant meetingAt, MeetingStatus status) {
	}

	record JoinedParticipant(@JsonProperty("meeting_id") long meetingId,
			@JsonProperty("participant_id") long participantId, String nickname) {
	}

	record ParticipantView(@JsonProperty("participant_id") long participantId, String label, String nickname,
			@JsonProperty("is_host") boolean host, @JsonProperty("origin_status") String originStatus) {
	}

	record ParticipantSummary(int capacity, @JsonProperty("participant_count") int participantCount,
			@JsonProperty("origin_completed_count") int originCompletedCount, List<ParticipantView> participants) {
	}

	record MeetingDetail(@JsonProperty("meeting_id") long meetingId, String name,
			@JsonProperty("meeting_at") OffsetDateTime meetingAt, List<MeetingPurpose> purposes, int capacity,
			MeetingStatus status, @JsonProperty("host_participant_id") long hostParticipantId,
			@JsonProperty("participant_count") int participantCount,
			@JsonProperty("origin_completed_count") int originCompletedCount,
			@JsonProperty("needs_recalculation") boolean needsRecalculation, List<ParticipantView> participants) {
	}
}
