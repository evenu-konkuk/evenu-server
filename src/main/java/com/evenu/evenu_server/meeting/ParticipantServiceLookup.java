package com.evenu.evenu_server.meeting;

import java.sql.Types;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Component;

@Component
class ParticipantServiceLookup {
	private final JdbcTemplate jdbc;
	private final MeetingRoomStore rooms;

	ParticipantServiceLookup(JdbcTemplate jdbc, MeetingRoomStore rooms) {
		this.jdbc = jdbc;
		this.rooms = rooms;
	}

	void require(long room, Long user, String guest) {
		rooms.byId(room, false).requireActive();
		if (!Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM meeting_participants WHERE meeting_id = ?
				AND (user_id = ? OR guest_token_hash = ?))
				""", Boolean.class, room, new SqlParameterValue(Types.BIGINT, user),
				new SqlParameterValue(Types.CHAR, guest)))) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
	}
}
