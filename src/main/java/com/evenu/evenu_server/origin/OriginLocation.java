package com.evenu.evenu_server.origin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

public record OriginLocation(
		@JsonProperty("place_name") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 255) String placeName,
		@Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 255) String address,
		@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "-90", maximum = "90") BigDecimal lat,
		@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "-180", maximum = "180") BigDecimal lng) {

	private static final BigDecimal HALF_COORDINATE_UNIT = new BigDecimal("0.00000005");

	public OriginLocation validated() {
		return new OriginLocation(requiredText(placeName, "장소명"), requiredText(address, "주소"),
				coordinate(lat, 90), coordinate(lng, 180));
	}

	public static OriginLocation read(ResultSet row) throws SQLException {
		return new OriginLocation(row.getString("place_name"), row.getString("address"),
				row.getBigDecimal("lat"), row.getBigDecimal("lng"));
	}

	private static String requiredText(String value, String field) {
		String trimmed = value == null ? "" : value.strip();
		if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > 255) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, field + "은(는) 1~255자여야 합니다.");
		}
		return trimmed;
	}

	private static BigDecimal coordinate(BigDecimal value, int limit) {
		if (value == null || value.abs().compareTo(BigDecimal.valueOf(limit)) > 0) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "좌표가 유효한 범위를 벗어났습니다.");
		}
		return value.abs().compareTo(HALF_COORDINATE_UNIT) < 0
				? BigDecimal.ZERO.setScale(7) : value.setScale(7, RoundingMode.HALF_UP);
	}
}
