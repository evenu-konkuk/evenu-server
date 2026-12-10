package com.evenu.evenu_server.meeting;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
class CandidateDetails {

	private static final Map<String, String> CATEGORIES = Map.of("RESTAURANT", "FD6", "CAFE", "CE7", "ACTIVITY", "CT1");
	private static final Map<String, String> PURPOSE = Map.of("RESTAURANT", "MEAL", "CAFE", "CAFE", "ACTIVITY", "ACTIVITY");
	private final JdbcTemplate jdbc;
	private final TransactionTemplate read;
	private final ParticipantService participants;
	private final CalculationService calculations;
	private final ExternalHttp http;
	private final JsonMapper json;

	private final KakaoTransitClient kakaoTransit;
	private final String detailUrl;
	private final String routeKey;
	private final String categoryUrl;
	private final String mapKey;

	CandidateDetails(JdbcTemplate jdbc, PlatformTransactionManager transactions, ParticipantService participants,
			CalculationService calculations, ExternalHttp http, JsonMapper json, KakaoTransitClient kakaoTransit,
			@Value("${EVENU_ARRIVAL_ROUTE_DETAIL_URL:}") String detailUrl, @Value("${EVENU_ARRIVAL_ROUTE_API_KEY:}") String routeKey,
			@Value("${evenu.kakao-map.category-url:https://dapi.kakao.com/v2/local/search/category.json}") String categoryUrl,
			@Value("${KAKAO_MAP_REST_API_KEY:}") String mapKey) {
		this.jdbc = jdbc;
		this.read = new TransactionTemplate(transactions);
		this.read.setReadOnly(true);
		this.participants = participants;
		this.calculations = calculations;
		this.http = http;
		this.json = json;
		this.detailUrl = detailUrl;
		this.kakaoTransit = kakaoTransit;
		this.routeKey = routeKey;
		this.categoryUrl = categoryUrl;
		this.mapKey = mapKey;
	}

	JsonNode routes(long id, String candidateId, Long user, String guest, RouteTimeBasis requestedBasis) {
		var plan = read.execute(transaction -> {
			var candidate = load(id, candidateId, user, guest);
			var inputs = candidate.candidate().path("participant_times");
			var origins = new java.util.ArrayList<Origin>();
			for (JsonNode input : inputs) {
				long participantId = input.path("participant_id").longValue();
				var origin = jdbc.query("""
						SELECT p.label, o.lat, o.lng FROM participant_origins o
						JOIN meeting_participants p ON p.id=o.participant_id WHERE p.meeting_id=? AND p.id=?
						""", rows -> {
					if (!rows.next()) throw new BusinessException(ErrorCode.RECOMMENDATIONS_STALE);
					return new Origin(participantId, rows.getString("label"), rows.getBigDecimal("lat"), rows.getBigDecimal("lng"));
				}, id, participantId);
				origins.add(origin);
			}
			return new Plan(candidate, origins);
		});
		var timeBasis = requestedBasis == null ? plan.candidate().timeBasis() : requestedBasis;
		if (plan.candidate().timeBasis() == RouteTimeBasis.UNSCHEDULED && timeBasis == RouteTimeBasis.ARRIVE_BY) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "이 추천은 일반 경로 기준으로 계산되었습니다.");
		}
		if (timeBasis == RouteTimeBasis.ARRIVE_BY && detailUrl.isBlank()) throw new BusinessException(ErrorCode.ROUTE_DETAIL_UNAVAILABLE);
		var out = json.createObjectNode();
		out.put("candidate_id", candidateId);
		out.set("place_name", plan.candidate().candidate().path("place_name"));
		out.put("time_basis", timeBasis.name());
		var routes = out.putArray("routes");
		for (Origin origin : plan.origins()) {
			if (timeBasis == RouteTimeBasis.UNSCHEDULED) {
				var destination = plan.candidate().candidate();
				routes.add(kakaoTransit.route(origin.lat(), origin.lng(), destination.path("lat").decimalValue(),
						destination.path("lng").decimalValue()).detail().put("participant_id", origin.id()).put("label", origin.label()));
			} else {
				routes.add(route(plan.candidate(), origin));
			}
		}
		recheck(id, candidateId, user, guest, plan.candidate());
		return out;
	}

	private JsonNode route(Candidate candidate, Origin origin) {
		var request = http.client().post().uri(URI.create(detailUrl)).contentType(MediaType.APPLICATION_JSON);
		if (!routeKey.isBlank()) request.headers(headers -> headers.setBearerAuth(routeKey));
		var destination = candidate.candidate();
		var raw = http.read(request.body(Map.of("arrive_at", candidate.at().toString(),
				"origin", Map.of("lat", origin.lat(), "lng", origin.lng()),
				"destination", Map.of("lat", destination.path("lat"), "lng", destination.path("lng")))),
				ErrorCode.ROUTE_API_ERROR, ErrorCode.ROUTE_API_TIMEOUT);
		var route = json.createObjectNode().put("participant_id", origin.id()).put("label", origin.label());
		String status = raw.path("status").asString("");
		if (status.equals("no_route")) return route.put("status", status);
		if (!status.equals("ok") && !status.equals("walk_only")) throw new BusinessException(ErrorCode.ROUTE_API_ERROR);
		if (!candidate.at().equals(instant(raw.path("arrive_at")))) throw new BusinessException(ErrorCode.ROUTE_API_ERROR);
		if (!raw.path("segments").isArray()) throw new BusinessException(ErrorCode.ROUTE_DETAIL_UNAVAILABLE);
		route.put("status", status);
		minutes(raw, "total_time", route, "total_time_min");
		minutes(raw, "walking_time", route, "walking_time_min");
		number(raw, "transfer_count", route);
		number(raw, "fare", route);
		if (instant(raw.path("recommended_departure_at")) != null) {
			route.set("recommended_departure_at", raw.path("recommended_departure_at"));
		}
		var segments = route.putArray("segments");
		for (JsonNode segment : raw.path("segments")) {
			var projected = segments.addObject();
			for (String field : new String[] {"type", "line", "from", "to"}) {
				if (segment.path(field).isString()) projected.set(field, segment.path(field));
			}
			minutes(segment, "duration", projected, "duration_min");
		}
		return route;
	}

	JsonNode nearby(long id, String code, Long user, String guest, String category, String sort, int page, int size) {
		if (category == null || !CATEGORIES.containsKey(category) || !(sort.equals("DISTANCE") || sort.equals("ACCURACY"))
				|| page < 1 || page > 45 || size < 1 || size > 15) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "주변 장소 조회 조건이 올바르지 않습니다.");
		}
		var candidate = read.execute(transaction -> load(id, code, user, guest));
		if (mapKey.isBlank()) throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		var node = candidate.candidate();
		URI uri = UriComponentsBuilder.fromUriString(categoryUrl).queryParam("category_group_code", CATEGORIES.get(category))
				.queryParam("x", node.path("lng").decimalValue()).queryParam("y", node.path("lat").decimalValue())
				.queryParam("radius", 1000).queryParam("sort", sort.toLowerCase(java.util.Locale.ROOT))
				.queryParam("page", page).queryParam("size", size).build().toUri();
		var raw = http.read(http.client().get().uri(uri).header("Authorization", "KakaoAK " + mapKey),
				ErrorCode.PLACE_API_ERROR, ErrorCode.PLACE_API_TIMEOUT);
		if (!raw.path("documents").isArray() || !raw.path("meta").path("total_count").isIntegralNumber()) {
			throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		}
		var result = json.createObjectNode().put("candidate_id", code).put("category", category);
		result.set("total_count", raw.path("meta").path("total_count"));
		var places = result.putArray("places");
		for (JsonNode item : raw.path("documents")) {
			var place = places.addObject().put("place_id", placeText(item, "id")).put("name", placeText(item, "place_name"))
					.put("category_name", placeText(item, "category_name")).put("place_url", placeText(item, "place_url"));
			try {
				place.put("distance_m", Integer.parseInt(placeText(item, "distance")));
			} catch (NumberFormatException exception) {
				throw new BusinessException(ErrorCode.PLACE_API_ERROR);
			}
			place.putNull("walking_time_min");
			place.put("reason", candidate.purposes().contains(PURPOSE.get(category))
					? "모임 목적에 맞는 주변 장소입니다." : "추천 거점 주변의 장소입니다.");
		}
		recheck(id, code, user, guest, candidate);
		return result;
	}

	private Candidate load(long id, String code, Long user, String guest) {
		var room = participants.requireParticipant(id, user, guest);
		var current = calculations.current(room);
		var candidate = CalculationService.candidate(current, code);
		return new Candidate(candidate, current.path("calculation_id").stringValue(), room.meetingAt(),
				RouteTimeBasis.valueOf(current.path("time_basis").stringValue()), jdbc.queryForList("SELECT purpose FROM meeting_purposes WHERE meeting_id=?", String.class, id));
	}

	private void recheck(long id, String code, Long user, String guest, Candidate original) {
		var current = read.execute(transaction -> load(id, code, user, guest));
		if (!current.calculationId().equals(original.calculationId())) {
			throw new BusinessException(ErrorCode.RECOMMENDATIONS_STALE);
		}
	}

	private static String placeText(JsonNode item, String field) {
		if (!item.path(field).isString()) throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		return item.path(field).stringValue();
	}

	private static Instant instant(JsonNode value) {
		try {
			return value.isString() ? Instant.parse(value.stringValue()) : null;
		} catch (DateTimeParseException exception) {
			return null;
		}
	}

	private static void minutes(JsonNode from, String field, ObjectNode to, String output) {
		var value = from.path(field);
		if (value.isNumber() && value.decimalValue().signum() >= 0) {
			to.put(output, value.decimalValue().divide(BigDecimal.valueOf(60), 2, java.math.RoundingMode.HALF_UP));
		}
	}

	private static void number(JsonNode from, String field, ObjectNode to) {
		var value = from.path(field);
		if (value.isIntegralNumber() && value.longValue() >= 0) to.set(field, value);
	}

	private record Origin(long id, String label, BigDecimal lat, BigDecimal lng) {}
	private record Candidate(JsonNode candidate, String calculationId, Instant at, RouteTimeBasis timeBasis, java.util.List<String> purposes) {}
	private record Plan(Candidate candidate, java.util.List<Origin> origins) {}
}
