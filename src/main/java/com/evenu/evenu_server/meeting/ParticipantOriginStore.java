package com.evenu.evenu_server.meeting;

import com.evenu.evenu_server.origin.OriginLocation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class ParticipantOriginStore {

	private final JdbcTemplate jdbc;

	ParticipantOriginStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	boolean copyDefault(long meetingId, long userId) {
		int inserted = jdbc.update("""
				INSERT INTO participant_origins (participant_id, place_name, address, lat, lng)
				SELECT p.id, o.place_name, o.address, o.lat, o.lng
				FROM meeting_participants p
				JOIN member_origins o ON o.user_id = p.user_id AND o.default_marker = 1
				WHERE p.meeting_id = ? AND p.user_id = ?
				""", meetingId, userId);
		if (inserted == 0) {
			return false;
		}
		jdbc.update("""
				UPDATE meeting_participants SET origin_status = 'COMPLETED', default_origin_applied = TRUE
				WHERE meeting_id = ? AND user_id = ?
				""", meetingId, userId);
		return true;
	}

	OriginLocation find(long participantId) {
		return jdbc.query("""
				SELECT place_name, address, lat, lng FROM participant_origins WHERE participant_id = ?
				""", rows -> {
			return rows.next() ? OriginLocation.read(rows) : null;
		}, participantId);
	}

	void save(long participantId, OriginLocation origin, boolean exists) {
		String sql = exists
				? "UPDATE participant_origins SET place_name = ?, address = ?, lat = ?, lng = ? WHERE participant_id = ?"
				: "INSERT INTO participant_origins (place_name, address, lat, lng, participant_id) VALUES (?, ?, ?, ?, ?)";
		jdbc.update(sql, origin.placeName(), origin.address(), origin.lat(), origin.lng(), participantId);
		jdbc.update("UPDATE meeting_participants SET origin_status = 'COMPLETED' WHERE id = ?", participantId);
	}
}
