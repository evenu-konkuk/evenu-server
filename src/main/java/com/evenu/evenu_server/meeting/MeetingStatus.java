package com.evenu.evenu_server.meeting;

import java.time.Duration;
import java.time.Instant;

enum MeetingStatus {
	WAITING, CALCULATING, RESULT, CONFIRMED, PAST, EXPIRED;

	MeetingStatus effectiveAt(Instant meetingAt, Instant now, Duration retention) {
		if (this == EXPIRED || !now.isBefore(meetingAt.plus(retention))) {
			return EXPIRED;
		}
		if (!now.isBefore(meetingAt)) {
			return PAST;
		}
		return this;
	}

	boolean acceptsNewParticipants() {
		return this == WAITING || this == CALCULATING || this == RESULT;
	}
}
