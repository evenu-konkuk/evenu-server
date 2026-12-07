package com.evenu.evenu_server.meeting;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.meeting.MeetingRoomStore.Room;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
class MeetingManagementService {

	private static final Set<String> PATCH_FIELDS = Set.of("name", "capacity", "meeting_at", "purposes");

	private final JdbcTemplate jdbc;
	private final MeetingRoomStore rooms;
	private final MeetingLifecycle lifecycle;
	private final MeetingEvents events;

	MeetingManagementService(JdbcTemplate jdbc, MeetingRoomStore rooms, MeetingLifecycle lifecycle, MeetingEvents events) {
		this.jdbc = jdbc;
		this.rooms = rooms;
		this.lifecycle = lifecycle;
		this.events = events;
	}

	@Transactional
	public void patch(long meetingId, long userId, JsonNode patch) {
		Room room = lockAsHost(meetingId, userId).requireActive();
		if (!patch.isObject() || PATCH_FIELDS.stream().filter(patch::has).count() != patch.size()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "수정할 수 없는 약속방 필드가 포함되어 있습니다.");
		}
		if (!editable(room) && !(room.status() == MeetingStatus.CONFIRMED && patch.size() == 1 && patch.has("name"))) {
			throw new BusinessException(ErrorCode.INVALID_MEETING_STATE,
					room.status() == MeetingStatus.CONFIRMED ? "확정된 약속은 이름만 수정할 수 있습니다."
							: "현재 상태에서는 약속방을 수정할 수 없습니다.");
		}

		var scheduled = patch.has("meeting_at") ? MeetingService.validateMeetingAt(text(patch.get("meeting_at")))
				: lifecycle.displayTime(room.meetingAt());
		var meetingAt = scheduled.toInstant().truncatedTo(ChronoUnit.MICROS);
		String name = patch.has("name") ? MeetingService.meetingName(text(patch.get("name")), scheduled) : room.name();
		int capacity = patch.has("capacity") ? MeetingService.validateCapacity(patch.get("capacity")) : room.capacity();
		if (patch.has("capacity") && capacity < jdbc.queryForObject(
				"SELECT COUNT(*) FROM meeting_participants WHERE meeting_id = ?", Integer.class, meetingId)) {
			throw new BusinessException(ErrorCode.CAPACITY_BELOW_PARTICIPANT_COUNT);
		}

		boolean purposesChanged = patch.has("purposes") && replacePurposes(meetingId, patch.get("purposes"));
		boolean timeChanged = !meetingAt.equals(room.meetingAt());
		boolean fieldsChanged = !name.equals(room.name()) || capacity != room.capacity() || timeChanged;
		if (fieldsChanged) {
			jdbc.update("UPDATE meetings SET name = ?, capacity = ?, meeting_at = ? WHERE id = ?",
					name, capacity, LocalDateTime.ofInstant(meetingAt, ZoneOffset.UTC), meetingId);
		}
		if (purposesChanged || timeChanged) {
			rooms.markResultStale(room);
		}
		if (fieldsChanged || purposesChanged) {
			events.publish(meetingId, "MEETING_UPDATED", null, null, room.status().name(), null);
		}
	}

	@Transactional
	public void delete(long meetingId, long userId) {
		lockAsHost(meetingId, userId);
		jdbc.update("DELETE FROM meetings WHERE id = ?", meetingId);
		events.publish(meetingId, "MEETING_DELETED", null, null, null, null);
	}

	@Transactional
	public void removeParticipant(long meetingId, long participantId, long userId) {
		Room room = lockAsHost(meetingId, userId).requireActive();
		if (!editable(room)) {
			throw new BusinessException(ErrorCode.INVALID_MEETING_STATE, "현재 상태에서는 참여자를 내보낼 수 없습니다.");
		}
		var participant = jdbc.query("""
				SELECT user_id, origin_status FROM meeting_participants WHERE meeting_id = ? AND id = ?
				""", rows -> {
			if (!rows.next()) {
				throw new BusinessException(ErrorCode.PARTICIPANT_NOT_FOUND);
			}
			return new RemovalTarget(rows.getObject("user_id", Long.class), "COMPLETED".equals(rows.getString("origin_status")));
		}, meetingId, participantId);
		if (Objects.equals(participant.userId(), room.hostUserId())) {
			throw new BusinessException(ErrorCode.CANNOT_REMOVE_HOST);
		}
		jdbc.update("DELETE FROM meeting_participants WHERE meeting_id = ? AND id = ?", meetingId, participantId);
		events.publish(meetingId, "PARTICIPANT_REMOVED", participantId, null, room.status().name(), null);
		if (participant.originCompleted()) {
			rooms.markResultStale(room);
		}
	}

	private Room lockAsHost(long meetingId, long userId) {
		var room = rooms.byId(meetingId, true);
		if (room.hostUserId() != userId) {
			throw new BusinessException(ErrorCode.FORBIDDEN, "방장만 약속방을 관리할 수 있습니다.");
		}
		return room;
	}

	private boolean replacePurposes(long meetingId, JsonNode input) {
		if (!input.isArray()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "약속 목적은 배열로 입력해야 합니다.");
		}
		var values = new ArrayList<String>();
		for (JsonNode value : input) {
			values.add(text(value));
		}
		var proposed = MeetingService.validatePurposes(values);
		var current = new HashSet<>(jdbc.query("""
				SELECT purpose FROM meeting_purposes WHERE meeting_id = ?
				""", (row, index) -> MeetingPurpose.valueOf(row.getString("purpose")), meetingId));
		if (proposed.equals(current)) {
			return false;
		}
		jdbc.update("DELETE FROM meeting_purposes WHERE meeting_id = ?", meetingId);
		for (MeetingPurpose purpose : proposed) {
			jdbc.update("INSERT INTO meeting_purposes (meeting_id, purpose) VALUES (?, ?)", meetingId, purpose.name());
		}
		return true;
	}

	private static boolean editable(Room room) {
		return room.status() == MeetingStatus.WAITING || room.status() == MeetingStatus.RESULT;
	}

	private static String text(JsonNode input) {
		if (!input.isString()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "문자열 필드의 형식이 올바르지 않습니다.");
		}
		return input.stringValue();
	}

	private record RemovalTarget(Long userId, boolean originCompleted) {
	}
}
