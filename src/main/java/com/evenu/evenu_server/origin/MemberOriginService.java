package com.evenu.evenu_server.origin;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.List;
import java.util.Map;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MemberOriginService {

	private final JdbcTemplate jdbc;
	private final SimpleJdbcInsert insert;

	MemberOriginService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.insert = new SimpleJdbcInsert(jdbc).withTableName("member_origins").usingGeneratedKeyColumns("id")
				.usingColumns("user_id", "label", "place_name", "address", "lat", "lng", "default_marker");
	}

	List<MemberOrigin> list(long userId) {
		return jdbc.query("""
				SELECT id, label, place_name, address, lat, lng, default_marker
				FROM member_origins WHERE user_id = ? ORDER BY id
				""", (row, index) -> {
			var location = OriginLocation.read(row);
			return new MemberOrigin(row.getLong("id"), Label.valueOf(row.getString("label")), location.placeName(),
					location.address(), location.lat(), location.lng(), row.getObject("default_marker") != null);
		}, userId);
	}

	@Transactional
	public long create(long userId, OriginRequest request) {
		lockUser(userId);
		OriginLocation origin = prepare(userId, 0, request);
		return insert.executeAndReturnKey(Map.of("user_id", userId, "label", request.label().name(),
				"place_name", origin.placeName(), "address", origin.address(), "lat", origin.lat(), "lng", origin.lng(),
				"default_marker", marker(request))).longValue();
	}

	@Transactional
	public void update(long userId, long originId, OriginRequest request) {
		lockUser(userId);
		requireOwned(userId, originId);
		OriginLocation origin = prepare(userId, originId, request);
		jdbc.update("""
				UPDATE member_origins SET label = ?, place_name = ?, address = ?, lat = ?, lng = ?, default_marker = ?
				WHERE user_id = ? AND id = ?
				""", request.label().name(), origin.placeName(), origin.address(), origin.lat(), origin.lng(),
				marker(request), userId, originId);
	}

	@Transactional
	public void delete(long userId, long originId) {
		lockUser(userId);
		if (jdbc.update("DELETE FROM member_origins WHERE user_id = ? AND id = ?", userId, originId) == 0) {
			throw new BusinessException(ErrorCode.ORIGIN_NOT_FOUND);
		}
	}

	private void lockUser(long userId) {
		Long locked = jdbc.query("SELECT id FROM users WHERE id = ? FOR UPDATE",
				rows -> rows.next() ? rows.getLong("id") : null, userId);
		if (locked == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
	}

	private void requireOwned(long userId, long originId) {
		if (count("SELECT COUNT(*) FROM member_origins WHERE user_id = ? AND id = ?", userId, originId) == 0) {
			throw new BusinessException(ErrorCode.ORIGIN_NOT_FOUND);
		}
	}

	private OriginLocation prepare(long userId, long excludedId, OriginRequest request) {
		if (request.label() == null || request.isDefault() == null) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "출발지 라벨과 기본 지정 여부를 입력해야 합니다.");
		}
		OriginLocation origin = new OriginLocation(request.placeName(), request.address(), request.lat(), request.lng()).validated();
		if (count("SELECT COUNT(*) FROM member_origins WHERE user_id = ? AND label = ? AND id <> ?",
				userId, request.label().name(), excludedId) > 0) {
			throw new BusinessException(ErrorCode.DUPLICATE_ORIGIN_LABEL);
		}
		if (request.isDefault()) {
			jdbc.update("UPDATE member_origins SET default_marker = NULL WHERE user_id = ? AND default_marker = 1", userId);
		}
		return origin;
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	private static SqlParameterValue marker(OriginRequest request) {
		return new SqlParameterValue(Types.INTEGER, request.isDefault() ? 1 : null);
	}

	enum Label {
		HOME, WORK, SCHOOL;

		@JsonCreator
		static Label fromJson(String value) {
			return Label.valueOf(value);
		}
	}

	@Schema(requiredProperties = {"label", "place_name", "address", "lat", "lng", "is_default"})
	record OriginRequest(Label label, @JsonProperty("place_name") String placeName, String address,
			BigDecimal lat, BigDecimal lng, @JsonProperty("is_default") Boolean isDefault) {
	}

	record MemberOrigin(@JsonProperty("origin_id") long originId, Label label,
			@JsonProperty("place_name") String placeName, String address, BigDecimal lat, BigDecimal lng,
			@JsonProperty("is_default") boolean isDefault) {
	}
}
