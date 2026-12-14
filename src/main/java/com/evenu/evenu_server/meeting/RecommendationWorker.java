package com.evenu.evenu_server.meeting;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.meeting.CalculationController.Metrics;
import com.evenu.evenu_server.meeting.CalculationController.ParticipantTime;
import com.evenu.evenu_server.meeting.CalculationController.Recommendation;
import com.evenu.evenu_server.meeting.CalculationController.RecommendationResult;
import com.evenu.evenu_server.meeting.CalculationService.Snapshot;
import com.evenu.evenu_server.meeting.CalculationService.UserOrigin;
import com.evenu.evenu_server.meeting.CalculationService.Work;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "evenu.calculation.worker-enabled", matchIfMissing = true)
class RecommendationWorker {

	private static final Logger LOG = LoggerFactory.getLogger(RecommendationWorker.class);
	private static final int TOP_K = 3;
	private static final Map<String, String> AI_PURPOSE = Map.of(
			"MEAL", "식사", "CAFE", "카페", "DRINK", "술자리", "STUDY", "스터디", "ACTIVITY", "놀거리", "ANY", "상관없음");

	private final CalculationService calculations;
	private final ExternalHttp http;
	private final JsonMapper json;
	private final AiRecommendationClient ai;
	private final KakaoTransitClient kakaoTransit;
	private final int maxCandidates;
	private final String routeUrl;
	private final String routeKey;

	RecommendationWorker(CalculationService calculations, ExternalHttp http, JsonMapper json,
			AiRecommendationClient ai, KakaoTransitClient kakaoTransit, @Value("${EVENU_AI_MAX_CANDIDATES:8}") int maxCandidates,
			@Value("${EVENU_ARRIVAL_ROUTE_URL:}") String routeUrl,
			@Value("${EVENU_ARRIVAL_ROUTE_API_KEY:}") String routeKey) {
		this.calculations = calculations;
		this.http = http;
		this.json = json;
		this.ai = ai;
		this.kakaoTransit = kakaoTransit;
		if (maxCandidates < 1 || maxCandidates > 40) {
			throw new IllegalArgumentException("EVENU_AI_MAX_CANDIDATES must be between 1 and 40");
		}
		this.maxCandidates = maxCandidates;
		this.routeUrl = routeUrl;
		this.routeKey = routeKey;
	}

	// One job at a time per process. Route lookups within a job are serial.
	@Scheduled(fixedDelayString = "${evenu.calculation.poll-ms:1000}")
	void runNext() {
		for (var ticket : calculations.overdue()) {
			calculations.finish(ticket, null, ErrorCode.CALCULATION_TIMEOUT);
		}
		Work work = calculations.claim();
		if (work == null || !calculations.acquire(work.ticket())) {
			return;
		}
		try {
			JsonNode result = calculate(work);
			if (result != null) {
				calculations.finish(work.ticket(), result, null);
			}
		} catch (BusinessException exception) {
			calculations.finish(work.ticket(), null, exception.code());
		} catch (RuntimeException exception) {
			LOG.error("Calculation {} failed internally ({})", work.calculationId(), exception.getClass().getSimpleName());
			calculations.finish(work.ticket(), null, ErrorCode.INTERNAL_SERVER_ERROR);
		}
	}

	private JsonNode calculate(Work work) {
		Snapshot snapshot = json.readValue(work.snapshot(), Snapshot.class);
		boolean unscheduled = snapshot.timeBasis() == RouteTimeBasis.UNSCHEDULED;
		if (unscheduled ? !kakaoTransit.configured() : routeUrl.isBlank()) {
			throw new BusinessException(ErrorCode.ROUTE_PROVIDER_UNAVAILABLE);
		}
		String meeting = Long.toString(snapshot.meetingId());
		if (!calculations.stage(work.ticket(), "SELECTING_CANDIDATES")) {
			return null;
		}
		if (snapshot.origins().size() < 2 || snapshot.origins().size() > 10) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST);
		}
		JsonNode response = ai.candidates(work.calculationId(), Map.of("meeting_id", meeting, "calculation_id", work.calculationId(),
				"max_candidates", maxCandidates,
				"users", snapshot.origins().stream().map(origin -> Map.of("user_id", origin.externalId(),
						"lat", origin.lat(), "lng", origin.lng())).toList()));
		matchCalculation(response, meeting, work.calculationId());
		JsonNode rawCandidates = array(response, "candidates", maxCandidates);
		if (rawCandidates.isEmpty()) {
			throw new BusinessException(ErrorCode.NO_CANDIDATES);
		}
		Map<String, Candidate> candidates = new LinkedHashMap<>();
		for (JsonNode raw : rawCandidates) {
			var candidate = new Candidate(text(raw, "candidate_id"), text(raw, "place_name"), text(raw, "hub_type"),
					coordinate(raw, "lat", 90), coordinate(raw, "lng", 180), transitLines(raw));
			if (candidates.putIfAbsent(candidate.id(), candidate) != null) {
				throw invalidAiResponse();
			}
		}
		if (!calculations.stage(work.ticket(), "CALCULATING_ROUTES")) {
			return null;
		}

		var eligible = new LinkedHashMap<String, Candidate>();
		var routeInputs = new ArrayList<Map<String, Object>>();
		for (Candidate candidate : candidates.values()) {
			var routes = new ArrayList<Map<String, Object>>();
			for (UserOrigin origin : snapshot.origins()) {
				var route = unscheduled ? unscheduledRoute(origin, candidate)
						: route(snapshot.meetingAt(), origin, candidate);
				if (route == null) {
					break;
				}
				routes.add(route);
			}
			if (routes.size() == snapshot.origins().size()) {
				eligible.put(candidate.id(), candidate);
				routeInputs.add(Map.of("candidate_id", candidate.id(), "place_name", candidate.name(), "user_results", routes));
			}
		}
		if (eligible.isEmpty()) {
			throw new BusinessException(ErrorCode.NO_AVAILABLE_CANDIDATE);
		}
		if (!calculations.stage(work.ticket(), "RANKING")) {
			return null;
		}
		JsonNode ranking = ai.recommend(work.calculationId(), Map.of("meeting_id", meeting, "calculation_id", work.calculationId(),
				"candidates", routeInputs,
				"purposes", snapshot.purposes().stream().map(AI_PURPOSE::get).toList(),
				"options", Map.of("top_k", TOP_K, "include_reason", true)), snapshot.timeBasis());
		return result(work, snapshot, meeting, eligible, ranking);
	}

	private Map<String, Object> unscheduledRoute(UserOrigin origin, Candidate candidate) {
		var summary = kakaoTransit.route(origin.lat(), origin.lng(), candidate.lat(), candidate.lng()).summary();
		if (summary == null) {
			return null;
		}
		return Map.of("user_id", origin.externalId(), "status", "ok",
				"distance", summary.distance(), "total_time", summary.total(), "transfer_count", summary.transfers(),
				"walking_time", summary.walking(), "moving_time", summary.riding(), "waiting_time", NullNode.getInstance());
	}

	// The adapter contract must supply scheduled arrival and every scoring input explicitly.
	private Map<String, Object> route(String arriveAt, UserOrigin origin, Candidate candidate) {
		var request = http.client().post().uri(URI.create(routeUrl)).contentType(MediaType.APPLICATION_JSON);
		if (!routeKey.isBlank()) {
			request.headers(headers -> headers.setBearerAuth(routeKey));
		}
		JsonNode response = http.read(request.body(Map.of("arrive_at", arriveAt,
				"origin", Map.of("lat", origin.lat(), "lng", origin.lng()),
				"destination", Map.of("lat", candidate.lat(), "lng", candidate.lng()))),
				ErrorCode.ROUTE_API_ERROR, ErrorCode.ROUTE_API_TIMEOUT);
		String status = response.path("status").asString("");
		if (status.equals("no_route")) {
			return null;
		}
		if (!(status.equals("ok") || status.equals("walk_only")) || !sameArrival(response.path("arrive_at"), arriveAt)) {
			throw new BusinessException(ErrorCode.ROUTE_API_ERROR);
		}
		var result = new LinkedHashMap<String, Object>();
		result.put("user_id", origin.externalId());
		result.put("status", status);
		for (String field : List.of("distance", "total_time", "moving_time", "waiting_time", "walking_time", "transfer_count")) {
			JsonNode value = response.path(field);
			if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
				throw new BusinessException(ErrorCode.ROUTE_API_ERROR);
			}
			result.put(field, value.intValue());
		}
		return result;
	}

	private static boolean sameArrival(JsonNode value, String expected) {
		try {
			return value.isString() && Instant.parse(value.stringValue()).equals(Instant.parse(expected));
		} catch (DateTimeParseException exception) {
			return false;
		}
	}

	private JsonNode result(Work work, Snapshot snapshot, String meeting, Map<String, Candidate> candidates, JsonNode response) {
		matchCalculation(response, meeting, work.calculationId());
		var recommendations = new ArrayList<Recommendation>();
		var costs = new ArrayList<BigDecimal>();
		var used = new HashSet<String>();
		for (JsonNode raw : array(response, "top_recommendations", TOP_K)) {
			var candidate = candidates.get(text(raw, "candidate_id"));
			int rank = recommendations.size() + 1;
			if (candidate == null || !used.add(candidate.id()) || !raw.path("rank").isIntegralNumber()
					|| !raw.path("rank").canConvertToInt() || raw.path("rank").intValue() != rank) {
				throw invalidAiResponse();
			}
			text(raw, "place_name");
			text(raw, "hub_type");
			transitLines(raw);
			var metrics = raw.path("metrics");
			var scores = raw.path("scores");
			if (!scores.path("fairness_score").isIntegralNumber()) {
				throw invalidAiResponse();
			}
			if (scores.hasNonNull("purpose_score")) {
				finiteNumber(scores, "purpose_score");
			}
			costs.add(finiteNumber(scores, "cost"));
			recommendations.add(new Recommendation(rank, candidate.id(), candidate.name(), candidate.hubType(),
					candidate.lat(), candidate.lng(), candidate.transitLines(),
					choice(raw, "label_type", List.of("fairest", "purpose", "fastest")), text(raw, "label"),
					new Metrics(number(metrics, "avg_total_time_min"), number(metrics, "max_gap_min"),
							number(metrics, "avg_transfer_count")),
					participantTimes(raw, snapshot.origins()), optionalText(raw, "reason"),
					optionalChoice(raw, "reason_source", List.of("llm", "template"))));
		}
		if (recommendations.isEmpty()) {
			throw new BusinessException(ErrorCode.NO_AVAILABLE_CANDIDATE);
		}
		for (JsonNode row : array(response, "excluded", candidates.size())) {
			if (!candidates.containsKey(text(row, "candidate_id")) || !used.add(text(row, "candidate_id"))) {
				throw invalidAiResponse();
			}
			text(row, "reason");
		}
		JsonNode result = json.valueToTree(new RecommendationResult(snapshot.meetingId(), work.calculationId(), "RESULT", snapshot.timeBasis(),
				text(response, "algorithm_version"), text(response, "weights_version"), recommendations));
		for (int i = 0; i < recommendations.size(); i++) {
			((tools.jackson.databind.node.ObjectNode) result.path("recommendations").get(i)).put("_cost", costs.get(i));
		}
		return result;
	}

	private static List<ParticipantTime> participantTimes(JsonNode row, List<UserOrigin> origins) {
		Map<String, JsonNode> breakdown = new LinkedHashMap<>();
		for (JsonNode user : array(row, "user_breakdown", origins.size())) {
			if (breakdown.putIfAbsent(text(user, "user_id"), user) != null) {
				throw invalidAiResponse();
			}
		}
		var times = new ArrayList<ParticipantTime>();
		for (UserOrigin origin : origins) {
			JsonNode user = breakdown.get(origin.externalId());
			if (user == null) {
				throw invalidAiResponse();
			}
			times.add(new ParticipantTime(origin.id(), origin.label(), number(user, "total_time_min"),
					number(user, "perceived_time_min")));
		}
		return times;
	}

	private static void matchCalculation(JsonNode node, String meeting, String calculation) {
		if (!meeting.equals(text(node, "meeting_id"))
				|| (node.hasNonNull("calculation_id") && !calculation.equals(text(node, "calculation_id")))) {
			throw invalidAiResponse();
		}
	}

	private static List<String> transitLines(JsonNode node) {
		if (!node.has("transit_lines")) {
			return List.of();
		}
		var lines = new ArrayList<String>();
		for (JsonNode line : array(node, "transit_lines", 1000)) {
			if (!line.isString()) {
				throw invalidAiResponse();
			}
			lines.add(line.stringValue());
		}
		return lines;
	}

	private static String optionalText(JsonNode node, String key) {
		if (!node.hasNonNull(key)) {
			return null;
		}
		var field = node.path(key);
		if (!field.isString()) {
			throw invalidAiResponse();
		}
		return field.stringValue();
	}

	private static String optionalChoice(JsonNode node, String key, List<String> options) {
		return node.hasNonNull(key) ? choice(node, key, options) : null;
	}

	private static String choice(JsonNode node, String key, List<String> options) {
		String value = text(node, key);
		if (!options.contains(value)) {
			throw invalidAiResponse();
		}
		return value;
	}

	private static JsonNode array(JsonNode node, String key, int maximum) {
		JsonNode array = node.path(key);
		if (!array.isArray() || array.size() > maximum) {
			throw invalidAiResponse();
		}
		return array;
	}

	private static String text(JsonNode node, String key) {
		JsonNode field = node.path(key);
		if (!field.isString()) {
			throw invalidAiResponse();
		}
		String value = field.stringValue();
		if (value.isBlank() || value.length() > 1000) {
			throw invalidAiResponse();
		}
		return value;
	}

	private static BigDecimal coordinate(JsonNode node, String key, int max) {
		JsonNode value = node.path(key);
		if (!value.isNumber() || !Double.isFinite(value.doubleValue())
				|| value.decimalValue().abs().compareTo(BigDecimal.valueOf(max)) > 0) {
			throw invalidAiResponse();
		}
		return value.decimalValue();
	}

	private static BigDecimal number(JsonNode node, String key) {
		JsonNode value = node.path(key);
		if (finiteNumber(node, key).signum() < 0) {
			throw invalidAiResponse();
		}
		return value.decimalValue();
	}

	private static BigDecimal finiteNumber(JsonNode node, String key) {
		JsonNode value = node.path(key);
		if (!value.isNumber() || !Double.isFinite(value.doubleValue())) {
			throw invalidAiResponse();
		}
		return value.decimalValue();
	}

	private static BusinessException invalidAiResponse() {
		return new BusinessException(ErrorCode.INVALID_AI_RESPONSE);
	}

	private record Candidate(String id, String name, String hubType, BigDecimal lat, BigDecimal lng, List<String> transitLines) {
	}
}
