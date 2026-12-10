package com.evenu.evenu_server.meeting;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
class CalculationService {

	private final JdbcTemplate jdbc;
	private final MeetingRoomStore rooms;
	private final ParticipantService participants;
	private final JsonMapper json;
	private final long deadlineSeconds;
	private final RouteTimeBasis timeBasis;
	private final MeetingEvents events;

	CalculationService(JdbcTemplate jdbc, MeetingRoomStore rooms, ParticipantService participants, JsonMapper json, MeetingEvents events,
			@Value("${evenu.calculation.deadline-seconds:300}") long deadlineSeconds,
			@Value("${EVENU_RECOMMENDATION_TIME_BASIS:ARRIVE_BY}") RouteTimeBasis timeBasis) {
		this.jdbc = jdbc;
		this.rooms = rooms;
		this.participants = participants;
		this.json = json;
		this.deadlineSeconds = deadlineSeconds;
		this.timeBasis = timeBasis;
		this.events = events;
	}

	@Transactional
	public Started start(long meetingId, long userId, boolean excludeIncomplete) {
		var room = rooms.byId(meetingId, true);
		if (room.hostUserId() != userId) {
			throw new BusinessException(ErrorCode.FORBIDDEN, "방장만 추천 계산을 시작할 수 있습니다.");
		}
		room.requireActive();
		if (room.status() == MeetingStatus.CALCULATING) {
			throw new BusinessException(ErrorCode.CALCULATION_IN_PROGRESS);
		}
		if (room.status() != MeetingStatus.WAITING && room.status() != MeetingStatus.RESULT) {
			throw new BusinessException(ErrorCode.INVALID_MEETING_STATE);
		}
		List<UserOrigin> origins = jdbc.query("""
				SELECT p.id, p.label, o.lat, o.lng
				FROM meeting_participants p JOIN participant_origins o ON o.participant_id = p.id
				WHERE p.meeting_id = ? AND p.origin_status = 'COMPLETED' ORDER BY p.label
				""", (row, index) -> new UserOrigin(row.getLong("id"), row.getString("label"),
				row.getBigDecimal("lat"), row.getBigDecimal("lng")), meetingId);
		if (origins.size() < 2) {
			throw new BusinessException(ErrorCode.NOT_ENOUGH_PARTICIPANTS);
		}
		int count = jdbc.queryForObject("SELECT COUNT(*) FROM meeting_participants WHERE meeting_id = ?", Integer.class, meetingId);
		if (!excludeIncomplete && origins.size() != count) {
			throw new BusinessException(ErrorCode.INCOMPLETE_PARTICIPANTS);
		}
		var purposes = jdbc.queryForList("SELECT purpose FROM meeting_purposes WHERE meeting_id = ? ORDER BY purpose",
				String.class, meetingId);
		String id = UUID.randomUUID().toString();
		var snapshot = new Snapshot(meetingId, room.meetingAt().toString(), purposes, origins, timeBasis);
		jdbc.update("""
				INSERT INTO meeting_calculations (calculation_id, meeting_id, status, stage, snapshot, deadline_at)
				VALUES (?, ?, 'RUNNING', 'CHECKING_ORIGINS', ?, ?)
				""", id, meetingId, json.writeValueAsString(snapshot), utcNow().plusSeconds(deadlineSeconds));
		jdbc.update("UPDATE meetings SET status = 'CALCULATING' WHERE id = ?", meetingId);
		events.publish(meetingId, "CALCULATION_STARTED", null, id, "RUNNING", "CHECKING_ORIGINS");
		return new Started(id, meetingId, "RUNNING", "CHECKING_ORIGINS");
	}

	@Transactional(readOnly = true)
	public Progress progress(long meetingId, String publicId, Long userId, String guestHash) {
		participants.requireParticipant(meetingId, userId, guestHash);
		return jdbc.query("""
				SELECT calculation_id, status, stage, error_code FROM meeting_calculations
				WHERE meeting_id = ? AND calculation_id = ?
				""", rows -> {
			if (!rows.next() || !publicId.equals(rows.getString("calculation_id"))) {
				throw new BusinessException(ErrorCode.CALCULATION_NOT_FOUND);
			}
			String stage = rows.getString("stage");
			String code = rows.getString("error_code");
			return new Progress(publicId, meetingId, rows.getString("status"), stage,
					code == null ? message(stage) : ErrorCode.valueOf(code).message(), code);
		}, meetingId, publicId);
	}

	@Transactional(readOnly = true)
	public JsonNode recommendations(long meetingId, Long userId, String guestHash) {
		var room = participants.requireParticipant(meetingId, userId, guestHash);
		JsonNode result = current(room);
		for (JsonNode candidate : result.path("recommendations")) {
			((tools.jackson.databind.node.ObjectNode) candidate).remove("_cost");
		}
		return result;
	}

	JsonNode current(MeetingRoomStore.Room room) {
		if (room.status() == MeetingStatus.CALCULATING) {
			throw new BusinessException(ErrorCode.CALCULATION_IN_PROGRESS);
		}
		Latest latest = latest(room.id());
		if (latest == null || !"COMPLETED".equals(latest.status()) || latest.result() == null) {
			throw new BusinessException(ErrorCode.RECOMMENDATIONS_NOT_FOUND);
		}
		if (room.needsRecalculation()) {
			throw new BusinessException(ErrorCode.RECOMMENDATIONS_STALE);
		}
		var result = (tools.jackson.databind.node.ObjectNode) json.readTree(latest.result());
		if (!result.hasNonNull("time_basis")) {
			result.put("time_basis", RouteTimeBasis.ARRIVE_BY.name());
		}
		return result;
	}

	static JsonNode candidate(JsonNode result, String candidateId) {
		for (JsonNode candidate : result.path("recommendations")) {
			if (candidateId.equals(candidate.path("candidate_id").asString(""))) {
				return candidate;
			}
		}
		throw new BusinessException(ErrorCode.CANDIDATE_NOT_FOUND);
	}

	List<Ticket> overdue() {
		return jdbc.query("""
				SELECT id, meeting_id FROM meeting_calculations WHERE status = 'RUNNING' AND deadline_at <= ?
				ORDER BY deadline_at LIMIT 16
				""", (row, index) -> new Ticket(row.getLong("id"), row.getLong("meeting_id")), utcNow());
	}

	Work claim() {
		return jdbc.query("""
				SELECT id, meeting_id, calculation_id, snapshot FROM meeting_calculations
				WHERE status = 'RUNNING' AND started_at IS NULL AND deadline_at > ? ORDER BY id LIMIT 1
				""", rows -> {
			if (!rows.next()) {
				return null;
			}
			return new Work(new Ticket(rows.getLong("id"), rows.getLong("meeting_id")),
					rows.getString("calculation_id"), rows.getString("snapshot"));
		}, utcNow());
	}

	boolean acquire(Ticket ticket) {
		LocalDateTime now = utcNow();
		return jdbc.update("""
				UPDATE meeting_calculations SET started_at = ?
				WHERE id = ? AND status = 'RUNNING' AND started_at IS NULL AND deadline_at > ?
				""", now, ticket.id(), now) == 1;
	}

	@Transactional
	public boolean stage(Ticket ticket, String stage) {
		boolean changed = jdbc.update("""
				UPDATE meeting_calculations SET stage = ? WHERE id = ? AND status = 'RUNNING' AND deadline_at > ?
				""", stage, ticket.id(), utcNow()) == 1;
		if (changed) {
			events.publish(ticket.meetingId(), "CALCULATION_PROGRESS", null, publicId(ticket), "RUNNING", stage);
		}
		return changed;
	}

	@Transactional
	public void finish(Ticket ticket, JsonNode result, ErrorCode failure) {
		MeetingRoomStore.Room room;
		try {
			room = rooms.byId(ticket.meetingId(), true);
		} catch (BusinessException exception) {
			if (exception.code() == ErrorCode.MEETING_NOT_FOUND) {
				return;
			}
			throw exception;
		}
		Latest latest = latest(ticket.meetingId());
		if (latest == null) {
			return;
		}
		if (latest.id() != ticket.id()) {
			jdbc.update("""
					UPDATE meeting_calculations SET status = 'FAILED', stage = 'FAILED', error_code = ?, snapshot = NULL
					WHERE id = ? AND meeting_id = ? AND status = 'RUNNING'
					""", ErrorCode.CALCULATION_SUPERSEDED.name(), ticket.id(), ticket.meetingId());
			return;
		}
		if (!"RUNNING".equals(latest.status())) {
			return;
		}
		if (failure == null && !latest.deadline().isAfter(utcNow())) {
			failure = ErrorCode.CALCULATION_TIMEOUT;
		}
		if (failure == null && room.status() != MeetingStatus.CALCULATING) {
			failure = ErrorCode.INVALID_MEETING_STATE;
		}
		String status = failure == null ? "COMPLETED" : "FAILED";
		String publicId = publicId(ticket);
		jdbc.update("""
				UPDATE meeting_calculations SET status = ?, stage = ?, error_code = ?, result = ?, snapshot = NULL
				WHERE id = ?
				""", status, status, failure == null ? null : failure.name(),
				failure == null ? json.writeValueAsString(result) : null, ticket.id());
		if (failure == null) {
			int completed = jdbc.queryForObject("""
					SELECT COUNT(*) FROM meeting_participants p JOIN participant_origins o ON o.participant_id = p.id
					WHERE p.meeting_id = ? AND p.origin_status = 'COMPLETED'
					""", Integer.class, room.id());
			boolean changed = completed != json.readValue(latest.snapshot(), Snapshot.class).origins().size();
			jdbc.update("UPDATE meetings SET status = 'RESULT', needs_recalculation = ? WHERE id = ?", changed, room.id());
		} else {
			jdbc.update("UPDATE meetings SET status = 'WAITING' WHERE id = ? AND status = 'CALCULATING'", room.id());
		}
		events.publish(room.id(), "CALCULATION_" + status, null, publicId, status, status);
	}

	private String publicId(Ticket ticket) {
		return jdbc.queryForObject("SELECT calculation_id FROM meeting_calculations WHERE id = ?", String.class, ticket.id());
	}

	Latest latest(long meetingId) {
		return jdbc.query("""
				SELECT id, status, result, deadline_at, snapshot FROM meeting_calculations
				WHERE meeting_id = ? ORDER BY id DESC LIMIT 1
				""", rows -> {
			return rows.next() ? new Latest(rows.getLong("id"), rows.getString("status"), rows.getString("result"),
					rows.getObject("deadline_at", LocalDateTime.class), rows.getString("snapshot")) : null;
		}, meetingId);
	}

	private static LocalDateTime utcNow() {
		return LocalDateTime.now(ZoneOffset.UTC);
	}

	private static String message(String stage) {
		return switch (stage) {
			case "CHECKING_ORIGINS" -> "참여자의 출발지를 확인하고 있습니다.";
			case "SELECTING_CANDIDATES" -> "후보 장소를 선택하고 있습니다.";
			case "CALCULATING_ROUTES" -> "후보 장소까지의 경로를 계산하고 있습니다.";
			case "RANKING" -> "추천 순위를 계산하고 있습니다.";
			default -> "추천 계산이 완료됐습니다.";
		};
	}

	record Started(@JsonProperty("calculation_id") String calculationId, @JsonProperty("meeting_id") long meetingId,
			String status, String stage) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record Progress(@JsonProperty("calculation_id") String calculationId, @JsonProperty("meeting_id") long meetingId,
			String status, String stage, String message, @JsonProperty("error_code") String errorCode) {
	}

	record Snapshot(long meetingId, String meetingAt, List<String> purposes, List<UserOrigin> origins, RouteTimeBasis timeBasis) {
		Snapshot {
			if (timeBasis == null) timeBasis = RouteTimeBasis.ARRIVE_BY;
		}
	}

	record UserOrigin(long id, String label, BigDecimal lat, BigDecimal lng) {
		String externalId() {
			return Long.toString(id);
		}
	}

	record Ticket(long id, long meetingId) {
	}

	record Work(Ticket ticket, String calculationId, String snapshot) {
	}

	record Latest(long id, String status, String result, LocalDateTime deadline, String snapshot) {
	}
}
