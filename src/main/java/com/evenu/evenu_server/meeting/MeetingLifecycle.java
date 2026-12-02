package com.evenu.evenu_server.meeting;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class MeetingLifecycle {

	private static final ZoneId DISPLAY_ZONE = ZoneId.of("Asia/Seoul");
	private final Duration retention;

	MeetingLifecycle(@Value("${evenu.meeting.expiration-days:30}") long expirationDays) {
		if (expirationDays <= 0) {
			throw new IllegalArgumentException("evenu.meeting.expiration-days must be positive");
		}
		this.retention = Duration.ofDays(expirationDays);
	}

	MeetingStatus statusAt(String storedStatus, Instant meetingAt) {
		return statusAt(storedStatus, meetingAt, Instant.now());
	}

	MeetingStatus statusAt(String storedStatus, Instant meetingAt, Instant now) {
		return MeetingStatus.valueOf(storedStatus).effectiveAt(meetingAt, now, retention);
	}

	OffsetDateTime displayTime(Instant meetingAt) {
		return meetingAt.atZone(DISPLAY_ZONE).toOffsetDateTime();
	}
}
