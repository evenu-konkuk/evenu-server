package com.evenu.evenu_server.meeting;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class MeetingRoomStore {

	private static final String COLUMNS =
			"SELECT id, host_user_id, name, capacity, meeting_at, status, invite_code, needs_recalculation FROM meetings";

	private final JdbcTemplate jdbc;
	private final MeetingLifecycle lifecycle;

	MeetingRoomStore(JdbcTemplate jdbc, MeetingLifecycle lifecycle) {
		this.jdbc = jdbc;
		this.lifecycle = lifecycle;
	}

	Room byId(long meetingId, boolean lock) {
		return find("id = ?", meetingId, lock);
	}

	Room lockByInviteCode(String code) {
		return find("invite_code = ?", code, true);
	}

	private Room find(String condition, Object key, boolean lock) {
		return jdbc.query(COLUMNS + " WHERE " + condition + " AND status <> 'DELETED'" + (lock ? " FOR UPDATE" : ""),
				rows -> {
					if (!rows.next() || (key instanceof String code && !code.equals(rows.getString("invite_code")))) {
						throw new BusinessException(ErrorCode.MEETING_NOT_FOUND);
					}
					Instant meetingAt = rows.getObject("meeting_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
					return new Room(rows.getLong("id"), rows.getLong("host_user_id"), rows.getString("name"),
							rows.getInt("capacity"), meetingAt, lifecycle.statusAt(rows.getString("status"), meetingAt),
							rows.getString("invite_code"), rows.getBoolean("needs_recalculation"));
				}, key);
	}

	boolean markResultStale(Room room) {
		if (room.status() == MeetingStatus.RESULT && !room.needsRecalculation()) {
			jdbc.update("UPDATE meetings SET needs_recalculation = TRUE WHERE id = ?", room.id());
			return true;
		}
		return room.needsRecalculation();
	}

	record Room(long id, long hostUserId, String name, int capacity, Instant meetingAt, MeetingStatus status,
			String inviteCode, boolean needsRecalculation) {

		Room requireActive() {
			if (status == MeetingStatus.EXPIRED) {
				throw new BusinessException(ErrorCode.MEETING_EXPIRED);
			}
			return this;
		}
	}
}
