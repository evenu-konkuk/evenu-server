package com.evenu.evenu_server.meeting;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
class ConfirmationService {

	private static final SecureRandom RANDOM = new SecureRandom();
	private final JdbcTemplate jdbc;
	private final MeetingRoomStore rooms;
	private final MeetingLifecycle lifecycle;
	private final CalculationService calculations;
	private final JsonMapper json;
	private final MeetingEvents events;

	ConfirmationService(JdbcTemplate jdbc, MeetingRoomStore rooms, MeetingLifecycle lifecycle,
			CalculationService calculations, JsonMapper json, MeetingEvents events) {
		this.jdbc = jdbc;
		this.rooms = rooms;
		this.lifecycle = lifecycle;
		this.calculations = calculations;
		this.json = json;
		this.events = events;
	}

	@Transactional
	public Confirmed confirm(long id, long user, String candidateId) {
		var room = hostRoom(id, user);
		if (room.status() != MeetingStatus.RESULT) {
			throw new BusinessException(ErrorCode.INVALID_MEETING_STATE);
		}
		JsonNode result = calculations.current(room);
		JsonNode candidate = CalculationService.candidate(result, candidateId);
		var selected = new Selected(candidateId, candidate.path("place_name").stringValue(), candidate.path("rank").intValue());
		var training = json.createObjectNode();
		training.put("meeting_id", id);
		training.set("purposes", json.valueToTree(jdbc.queryForList(
				"SELECT purpose FROM meeting_purposes WHERE meeting_id = ? ORDER BY purpose", String.class, id)));
		training.put("participant_count", candidate.path("participant_times").size());
		training.set("selected_candidate", json.valueToTree(selected));
		var time = lifecycle.displayTime(room.meetingAt());
		training.put("meeting_day", time.getDayOfWeek().name());
		training.put("meeting_hour", time.getHour());
		training.put("recorded_at", Instant.now().toString());
		training.set("algorithm_version", result.path("algorithm_version"));
		training.set("weights_version", result.path("weights_version"));
		training.set("time_basis", result.path("time_basis"));
		var trainingCandidates = training.putArray("candidates");
		var publicCandidates = json.createArrayNode();
		for (JsonNode row : result.path("recommendations")) {
			var score = trainingCandidates.addObject();
			score.set("candidate_id", row.path("candidate_id"));
			score.set("rank", row.path("rank"));
			score.set("label", row.path("label"));
			score.set("cost", row.has("_cost") ? row.get("_cost") : json.nullNode());
			var summary = publicCandidates.addObject();
			summary.set("rank", row.path("rank"));
			summary.set("place_name", row.path("place_name"));
			summary.set("label", row.path("label"));
			summary.set("avg_total_time_min", row.path("metrics").path("avg_total_time_min"));
		}
		byte[] random = new byte[32];
		RANDOM.nextBytes(random);
		String code = HexFormat.of().formatHex(random);
		jdbc.update("""
				INSERT INTO meeting_confirmations(meeting_id, share_code, candidate_id, candidate_rank, valid, training_data, public_candidates)
				VALUES (?, ?, ?, ?, TRUE, ?, ?)
				""", id, code, candidateId, selected.rank(), json.writeValueAsString(training), json.writeValueAsString(publicCandidates));
		jdbc.update("UPDATE meetings SET status='CONFIRMED', confirmed_place_name=? WHERE id=?", selected.placeName(), id);
		events.publish(id, "MEETING_CONFIRMED", null, null, "CONFIRMED", null);
		return new Confirmed(id, "CONFIRMED", selected, code, "/results/" + code);
	}

	@Transactional
	public Cancelled cancel(long id, long user) {
		var room = hostRoom(id, user);
		if (room.status() != MeetingStatus.CONFIRMED) {
			throw new BusinessException(ErrorCode.INVALID_MEETING_STATE);
		}
		jdbc.update("UPDATE meeting_confirmations SET valid=FALSE WHERE meeting_id=? AND valid=TRUE", id);
		jdbc.update("UPDATE meetings SET status='RESULT', confirmed_place_name=NULL WHERE id=?", id);
		events.publish(id, "CONFIRMATION_CANCELLED", null, null, "RESULT", null);
		return new Cancelled(id, "RESULT");
	}

	@Transactional(readOnly = true)
	public PublicResult shared(String code) {
		if (!code.matches("[0-9a-f]{64}")) {
			throw new BusinessException(ErrorCode.SHARE_NOT_FOUND);
		}
		return jdbc.query("""
				SELECT m.name, m.meeting_at, m.status, m.confirmed_place_name, c.public_candidates, c.training_data
				FROM meeting_confirmations c JOIN meetings m ON m.id=c.meeting_id
				WHERE c.share_code=? AND c.valid=TRUE AND m.status IN ('CONFIRMED', 'PAST', 'EXPIRED')
				""", rows -> {
			if (!rows.next()) {
				throw new BusinessException(ErrorCode.SHARE_NOT_FOUND);
			}
			var at = rows.getObject("meeting_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
			if (lifecycle.statusAt(rows.getString("status"), at) == MeetingStatus.EXPIRED) {
				throw new BusinessException(ErrorCode.MEETING_EXPIRED);
			}
			return new PublicResult(rows.getString("name"), lifecycle.displayTime(at), "CONFIRMED",
					RouteTimeBasis.valueOf(json.readTree(rows.getString("training_data")).path("time_basis").asString("ARRIVE_BY")),
					new Place(rows.getString("confirmed_place_name")), json.readTree(rows.getString("public_candidates")));
		}, code);
	}

	private MeetingRoomStore.Room hostRoom(long id, long user) {
		var room = rooms.byId(id, true);
		if (room.hostUserId() != user) {
			throw new BusinessException(ErrorCode.FORBIDDEN, "방장만 확정하거나 취소할 수 있습니다.");
		}
		return room.requireActive();
	}

	record Selected(@JsonProperty("candidate_id") String candidateId, @JsonProperty("place_name") String placeName, int rank) {}
	record Place(@JsonProperty("place_name") String placeName) {}
	record Confirmed(@JsonProperty("meeting_id") long meetingId, String status,
			@JsonProperty("confirmed_candidate") Selected confirmedCandidate, @JsonProperty("share_code") String shareCode,
			@JsonProperty("share_url") String shareUrl) {}
	record Cancelled(@JsonProperty("meeting_id") long meetingId, String status) {}
	record PublicResult(@JsonProperty("meeting_name") String meetingName, @JsonProperty("meeting_at") OffsetDateTime meetingAt,
			String status, @JsonProperty("time_basis") RouteTimeBasis timeBasis, @JsonProperty("confirmed_candidate") Place confirmedCandidate, JsonNode recommendations) {}
}
