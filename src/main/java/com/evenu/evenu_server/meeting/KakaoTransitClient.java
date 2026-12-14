package com.evenu.evenu_server.meeting;

import java.math.BigDecimal;
import java.util.List;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
class KakaoTransitClient {

	private final ExternalHttp http;
	private final JsonMapper json;
	private final String endpoint;
	private final String key;

	KakaoTransitClient(ExternalHttp http, JsonMapper json,
			@Value("${evenu.kakao-map.transit-url:https://dapi.kakao.com/v2/routing/publictraffic}") String endpoint,
			@Value("${KAKAO_MAP_REST_API_KEY:}") String key) {
		this.http = http;
		this.json = json;
		this.endpoint = endpoint;
		this.key = key;
	}

	boolean configured() {
		return !key.isBlank();
	}

	TransitRoute route(BigDecimal fromLat, BigDecimal fromLng, BigDecimal toLat, BigDecimal toLng) {
		if (!configured()) {
			throw new BusinessException(ErrorCode.ROUTE_DETAIL_UNAVAILABLE, "카카오맵 대중교통 REST 키가 설정되지 않았습니다.");
		}
		var uri = UriComponentsBuilder.fromUriString(endpoint)
				.queryParam("start_x", fromLng.toPlainString()).queryParam("start_y", fromLat.toPlainString())
				.queryParam("end_x", toLng.toPlainString()).queryParam("end_y", toLat.toPlainString())
				.build().toUri();
		var request = http.client().get().uri(uri).header("Authorization", "KakaoAK " + key).retrieve()
				.onStatus(status -> status.value() == 401 || status.value() == 403,
						(sent, response) -> { throw new BusinessException(ErrorCode.KAKAO_TRANSIT_AUTHENTICATION_FAILED); })
				.onStatus(HttpStatus.TOO_MANY_REQUESTS::equals,
						(sent, response) -> { throw new BusinessException(ErrorCode.KAKAO_TRANSIT_QUOTA_EXCEEDED); });
		var raw = http.read(request, ErrorCode.KAKAO_TRANSIT_API_ERROR, ErrorCode.ROUTE_API_TIMEOUT,
				ErrorCode.KAKAO_TRANSIT_API_ERROR, ErrorCode.KAKAO_TRANSIT_API_ERROR);
		return project(raw);
	}

	private TransitRoute project(JsonNode raw) {
		String status = raw.path("status").asString("");
		var route = json.createObjectNode();
		if (List.of("NO_RESULTS", "STARTNODES_NULL", "ENDNODES_NULL", "EQUAL_POINTS").contains(status)) {
			return new TransitRoute(null, route.put("status", "no_route"));
		}
		var options = raw.path("routes");
		if (!"OK".equals(status) || !options.isArray() || options.isEmpty()) {
			throw invalid();
		}
		var first = options.get(0);
		var summary = first.path("properties");
		var steps = first.path("steps");
		if (!steps.isArray() || steps.isEmpty()) {
			throw invalid();
		}

		route.put("status", "ok");
		int distance = nonnegative(summary, "totalDistance");
		int total = nonnegative(summary, "totalTime");
		int transfers = nonnegative(summary, "transfers");
		route.put("distance_m", distance).put("total_time_min", minutes(total)).put("transfer_count", transfers);
		var fare = summary.path("fare").path("value");
		if (fare.isIntegralNumber() && fare.canConvertToInt() && fare.intValue() >= 0) {
			route.put("fare", fare.intValue());
		}

		long walking = 0;
		boolean hasWalkingStep = false;
		long riding = 0;
		var segments = route.putArray("segments");
		for (JsonNode rawStep : steps) {
			var step = rawStep.path("properties");
			String type = step.path("type").asString("");
			int seconds = nonnegative(step, "time");
			switch (type) {
				case "WALKING" -> {
					hasWalkingStep = true;
					walking += seconds;
				}
				case "BUS", "SUBWAY" -> riding += seconds;
				default -> throw invalid();
			}
			var segment = segments.addObject().put("type", "WALKING".equals(type) ? "WALK" : type)
					.put("duration_min", minutes(seconds)).put("distance_m", nonnegative(step, "distance"));
			var vehicle = step.path("vehicles").path(0).path("name");
			var stops = step.path("stops");
			copyText(segment, "line", vehicle);
			copyText(segment, "from", stops.path(0).path("name"));
			copyText(segment, "to", stops.path(stops.size() - 1).path("name"));
		}
		if (hasWalkingStep) {
			route.put("walking_time_min", minutes(walking));
		} else {
			route.putNull("walking_time_min");
		}
		route.put("moving_time_min", minutes(riding));
		route.put("unclassified_time_min", minutes(Math.max(0L, total - (walking + riding))));
		return new TransitRoute(new Summary(distance, total, transfers, walking, riding), route);
	}

	private static void copyText(ObjectNode node, String name, JsonNode value) {
		if (value.isString()) {
			node.set(name, value);
		}
	}

	private static int nonnegative(JsonNode node, String field) {
		var value = node.path(field);
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
			throw invalid();
		}
		return value.intValue();
	}

	private static BigDecimal minutes(long seconds) {
		return BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(60), 2, java.math.RoundingMode.HALF_UP);
	}

	private static BusinessException invalid() {
		return new BusinessException(ErrorCode.KAKAO_TRANSIT_API_ERROR);
	}
	record TransitRoute(Summary summary, ObjectNode detail) {
	}

	record Summary(int distance, int total, int transfers, long walking, long riding) {
	}
}
