package com.evenu.evenu_server.meeting;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.meeting.InvitationController.InvitationDetail;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Service;

@Service
class InvitationService {

	private final JdbcTemplate jdbc;
	private final MeetingLifecycle lifecycle;

	InvitationService(JdbcTemplate jdbc, MeetingLifecycle lifecycle) {
		this.jdbc = jdbc;
		this.lifecycle = lifecycle;
	}

	InvitationDetail detail(String inviteCode, Long userId, String guestHash) {
		return jdbc.query("""
				SELECT m.id, m.name, m.invite_code, host.nickname, m.meeting_at, m.capacity, m.status, purpose.purpose,
				       (SELECT COUNT(*) FROM meeting_participants p WHERE p.meeting_id = m.id) AS participant_count,
				       EXISTS (SELECT 1 FROM meeting_participants p
				               WHERE p.meeting_id = m.id AND p.user_id = ?) AS member_joined,
				       EXISTS (SELECT 1 FROM meeting_participants p
				               WHERE p.meeting_id = m.id AND p.guest_token_hash = ?) AS guest_joined
				FROM meetings m
				JOIN users host ON host.id = m.host_user_id
				LEFT JOIN meeting_purposes purpose ON purpose.meeting_id = m.id
				WHERE m.invite_code = ? AND m.status <> 'DELETED'
				ORDER BY purpose.purpose
				""", rows -> {
			return readDetail(rows, inviteCode);
		}, new SqlParameterValue(Types.BIGINT, userId), new SqlParameterValue(Types.CHAR, guestHash), inviteCode);
	}

	private InvitationDetail readDetail(ResultSet rows, String inviteCode) throws SQLException {
		if (!rows.next() || !inviteCode.equals(rows.getString("invite_code"))) {
			throw new BusinessException(ErrorCode.MEETING_NOT_FOUND);
		}
		long meetingId = rows.getLong("id");
		String meetingName = rows.getString("name");
		String hostNickname = rows.getString("nickname");
		Instant meetingAt = rows.getObject("meeting_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
		int participantCount = rows.getInt("participant_count");
		int capacity = rows.getInt("capacity");
		MeetingStatus status = lifecycle.statusAt(rows.getString("status"), meetingAt);
		boolean alreadyJoined = rows.getBoolean("member_joined")
				|| (status != MeetingStatus.EXPIRED && rows.getBoolean("guest_joined"));
		boolean canJoin = !alreadyJoined && participantCount < capacity && status.acceptsNewParticipants();

		List<MeetingPurpose> purposes = new ArrayList<>();
		do {
			String purpose = rows.getString("purpose");
			if (purpose != null) {
				purposes.add(MeetingPurpose.valueOf(purpose));
			}
		} while (rows.next());
		return new InvitationDetail(meetingId, meetingName, hostNickname, lifecycle.displayTime(meetingAt),
				List.copyOf(purposes), participantCount, capacity, status, alreadyJoined, canJoin);
	}
}
