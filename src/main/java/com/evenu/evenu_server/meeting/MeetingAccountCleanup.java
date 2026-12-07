package com.evenu.evenu_server.meeting;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

@Component
public class MeetingAccountCleanup {

	private final JdbcTemplate jdbc;
	private final MeetingManagementService management;
	private final MeetingRoomStore rooms;
	private final MeetingEvents events;
	private final JsonMapper json;

	MeetingAccountCleanup(JdbcTemplate jdbc, MeetingManagementService management, MeetingRoomStore rooms,
			MeetingEvents events, JsonMapper json) {
		this.jdbc = jdbc;
		this.management = management;
		this.rooms = rooms;
		this.events = events;
		this.json = json;
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void withdraw(long userId) {
		var affected = jdbc.queryForList("""
				SELECT m.id FROM meetings m WHERE m.host_user_id = ? OR EXISTS (
					SELECT 1 FROM meeting_participants p WHERE p.meeting_id = m.id AND p.user_id = ?
				) ORDER BY m.id
				""", Long.class, userId, userId);
		for (long meetingId : affected) {
			var meeting = jdbc.query("""
					SELECT host_user_id, status, meeting_at FROM meetings WHERE id = ? FOR UPDATE
					""", rows -> {
				return rows.next() ? new Meeting(rows.getLong(1), rows.getString(2),
						rows.getObject(3, LocalDateTime.class)) : null;
			}, meetingId);
			if (meeting == null) {
				continue;
			}
			boolean hosted = meeting.hostId() == userId;
			if (hosted && "DELETED".equals(meeting.status())) {
				jdbc.update("DELETE FROM meetings WHERE id = ?", meetingId);
			} else if (hosted && meeting.upcoming()) {
				management.delete(meetingId, userId);
			} else {
				anonymize(meetingId, userId, hosted, meeting);
			}
		}
	}

	private void anonymize(long meetingId, long userId, boolean hosted, Meeting meeting) {
		var departed = new HashSet<Long>();
		boolean completed = jdbc.query("""
				SELECT id, origin_status FROM meeting_participants WHERE meeting_id = ? AND user_id = ? FOR UPDATE
				""", rows -> {
			boolean included = false;
			while (rows.next()) {
				departed.add(rows.getLong("id"));
				included |= "COMPLETED".equals(rows.getString("origin_status"));
			}
			return included;
		}, meetingId, userId);
		if (hosted) {
			jdbc.update("UPDATE meetings SET host_user_id=NULL WHERE id=?", meetingId);
			jdbc.update("""
					DELETE FROM participant_origins WHERE participant_id IN
						(SELECT id FROM meeting_participants WHERE meeting_id = ?)
					""", meetingId);
			jdbc.update("DELETE FROM meeting_participants WHERE meeting_id=? AND guest_token_hash IS NOT NULL", meetingId);
			jdbc.update("UPDATE meeting_participants SET origin_status='PENDING', default_origin_applied=FALSE WHERE meeting_id=?",
					meetingId);
		} else {
			for (long participant : departed) {
				jdbc.update("DELETE FROM participant_origins WHERE participant_id=?", participant);
			}
		}
		jdbc.update("""
				UPDATE meeting_participants SET user_id=NULL, nickname='탈퇴한 사용자', withdrawn=TRUE,
					origin_status='PENDING', default_origin_applied=FALSE WHERE meeting_id=? AND user_id=?
				""", meetingId, userId);
		scrubCalculations(meetingId, departed, hosted);
		if ("CALCULATING".equals(meeting.status())) {
			jdbc.update("UPDATE meetings SET status='WAITING' WHERE id=?", meetingId);
		} else if (!hosted && completed && "RESULT".equals(meeting.status())) {
			rooms.markResultStale(rooms.byId(meetingId, false));
		}
		if (!"DELETED".equals(meeting.status())) {
			events.publish(meetingId, "MEETING_UPDATED", null, null, null, null);
		}
	}

	private void scrubCalculations(long meetingId, Set<Long> departed, boolean archivedHost) {
		List<String> running = jdbc.queryForList("""
				SELECT calculation_id FROM meeting_calculations WHERE meeting_id=? AND status='RUNNING' FOR UPDATE
				""", String.class, meetingId);
		jdbc.update("""
				UPDATE meeting_calculations SET status='FAILED', stage='FAILED', error_code='CALCULATION_SUPERSEDED', snapshot=NULL
				WHERE meeting_id=? AND status='RUNNING'
				""", meetingId);
		for (String id : running) {
			events.publish(meetingId, "CALCULATION_FAILED", null, id, "FAILED", "FAILED");
		}
		var results = jdbc.query("""
				SELECT id, result FROM meeting_calculations WHERE meeting_id=? AND result IS NOT NULL FOR UPDATE
				""", (row, index) -> new StoredResult(row.getLong(1), row.getString(2)), meetingId);
		for (StoredResult stored : results) {
			JsonNode result = json.readTree(stored.content());
			boolean changed = false;
			for (JsonNode recommendation : result.path("recommendations")) {
				if (recommendation.path("participant_times") instanceof ArrayNode times) {
					for (int i = times.size() - 1; i >= 0; i--) {
						if (archivedHost || departed.contains(times.get(i).path("participant_id").asLong())) {
							times.remove(i);
							changed = true;
						}
					}
				}
			}
			if (changed) {
				jdbc.update("UPDATE meeting_calculations SET result=? WHERE id=?", json.writeValueAsString(result), stored.id());
			}
		}
	}

	private record StoredResult(long id, String content) {
	}

	private record Meeting(long hostId, String status, LocalDateTime time) {
		boolean upcoming() {
			return time.isAfter(LocalDateTime.now(ZoneOffset.UTC)) && !"EXPIRED".equals(status) && !"PAST".equals(status);
		}
	}
}
