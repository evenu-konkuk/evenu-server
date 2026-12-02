package com.evenu.evenu_server.meeting;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.JsonNode;

@Schema(requiredProperties = {"capacity", "meeting_at", "purposes"})
record CreateMeetingRequest(
		@Schema(maxLength = 20, description = "비어 있으면 약속 날짜로 기본 이름을 생성합니다.") String name,
		@Schema(implementation = Integer.class, minimum = "2", maximum = "10") JsonNode capacity,
		@JsonProperty("meeting_at") @Schema(type = "string", format = "date-time",
				description = "오프셋이 포함된 미래 도착 시각", example = "2026-12-12T19:00:00+09:00") String meetingAt,
		@ArraySchema(minItems = 1, uniqueItems = true, schema = @Schema(implementation = MeetingPurpose.class),
				arraySchema = @Schema(description = "ANY는 단독으로 선택해야 합니다.")) List<String> purposes) {
}
