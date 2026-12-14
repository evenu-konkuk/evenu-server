package com.evenu.evenu_server.meeting;

import java.net.URI;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@Component
class AiRecommendationClient {

	private static final Logger LOG = LoggerFactory.getLogger(AiRecommendationClient.class);
	private static final String DEFAULT_BASE_URL = "https://evenu-ai.onrender.com";

	private final ExternalHttp http;
	private final String base;
	private final String apiKey;

	AiRecommendationClient(ExternalHttp http, @Value("${EVENU_AI_BASE_URL:}") String base,
			@Value("${EVENU_AI_API_KEY:}") String apiKey) {
		this.http = http;
		this.base = base.isBlank() ? DEFAULT_BASE_URL : base.strip().replaceAll("/+$", "");
		this.apiKey = apiKey;
	}

	JsonNode candidates(String calculationId, Map<String, Object> body) {
		return post(calculationId, "candidates", body, false);
	}

	JsonNode recommend(String calculationId, Map<String, Object> body, RouteTimeBasis basis) {
		return post(calculationId, "recommend", body, basis == RouteTimeBasis.UNSCHEDULED);
	}

	Health health() {
		var response = read(http.client().get().uri(uri("/ai/v1/health")), false);
		var count = response.path("hub_count");
		if (!"ok".equals(response.path("status").asString("")) || !count.isIntegralNumber()
				|| !count.canConvertToInt() || count.intValue() < 0) {
			throw new BusinessException(ErrorCode.INVALID_AI_RESPONSE);
		}
		return new Health(version(response, "algorithm_version"), version(response, "weights_version"), count.intValue());
	}

	private JsonNode post(String calculationId, String stage, Map<String, Object> body, boolean unscheduled) {
		long started = System.nanoTime();
		try {
			var result = read(http.client().post().uri(uri("/ai/v1/" + stage))
					.contentType(MediaType.APPLICATION_JSON).body(body), unscheduled);
			LOG.info("ai_call calculation_id={} stage={} elapsed_ms={} outcome=success", calculationId, stage, elapsedMs(started));
			return result;
		} catch (BusinessException exception) {
			String reason = exception instanceof ExternalHttp.Timeout timeout ? timeout.kind().name() : exception.code().name();
			logFailure(calculationId, stage, started, exception.code(), reason);
			throw exception;
		} catch (RuntimeException exception) {
			logFailure(calculationId, stage, started, ErrorCode.INTERNAL_SERVER_ERROR, "UNEXPECTED_ERROR");
			throw exception;
		}
	}

	private static void logFailure(String calculationId, String stage, long started, ErrorCode code, String reason) {
		LOG.warn("ai_call calculation_id={} stage={} elapsed_ms={} outcome=failure error_code={} reason={}",
				calculationId, stage, elapsedMs(started), code, reason);
	}

	private static long elapsedMs(long started) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
	}

	private JsonNode read(RestClient.RequestHeadersSpec<?> request, boolean unscheduled) {
		if (apiKey.isBlank()) {
			throw new BusinessException(ErrorCode.AI_AUTHENTICATION_FAILED);
		}
		request.header("X-API-KEY", apiKey);
		return http.read(request.retrieve().onStatus(
				status -> status.equals(HttpStatus.UNAUTHORIZED) || status.equals(HttpStatus.FORBIDDEN),
				(sent, response) -> { throw new BusinessException(ErrorCode.AI_AUTHENTICATION_FAILED); })
				.onStatus(status -> unscheduled && status.value() == 422,
						(sent, response) -> { throw new BusinessException(ErrorCode.AI_UNSCHEDULED_REQUEST_REJECTED); }),
				ErrorCode.AI_SERVER_ERROR, ErrorCode.AI_SERVER_TIMEOUT, ErrorCode.INVALID_AI_RESPONSE,
				ErrorCode.AI_CONNECTION_FAILED);
	}

	private URI uri(String path) {
		return URI.create(base + path);
	}

	private static String version(JsonNode response, String name) {
		var value = response.path(name);
		if (!value.isString() || value.stringValue().isBlank()) {
			throw new BusinessException(ErrorCode.INVALID_AI_RESPONSE);
		}
		return value.stringValue();
	}

	record Health(String algorithmVersion, String weightsVersion, int hubCount) {
	}
}
