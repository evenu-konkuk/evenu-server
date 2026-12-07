package com.evenu.evenu_server.meeting;

import java.net.URI;
import java.util.Map;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@Component
class AiRecommendationClient {

	private final ExternalHttp http;
	private final String base;
	private final String token;

	AiRecommendationClient(ExternalHttp http, @Value("${EVENU_AI_BASE_URL:}") String base,
			@Value("${EVENU_AI_BEARER_TOKEN:}") String token) {
		this.http = http;
		this.base = base.replaceAll("/+$", "");
		this.token = token;
	}

	JsonNode candidates(Map<String, Object> body) {
		return post("/ai/v1/candidates", body);
	}

	JsonNode recommend(Map<String, Object> body) {
		return post("/ai/v1/recommend", body);
	}

	Health health() {
		var response = read(http.client().get().uri(uri("/ai/v1/health")));
		var count = response.path("hub_count");
		if (!"ok".equals(response.path("status").asString("")) || !count.isIntegralNumber()
				|| !count.canConvertToInt() || count.intValue() < 0) {
			throw new BusinessException(ErrorCode.INVALID_AI_RESPONSE);
		}
		return new Health(version(response, "algorithm_version"), version(response, "weights_version"), count.intValue());
	}

	private JsonNode post(String path, Map<String, Object> body) {
		return read(http.client().post().uri(uri(path)).contentType(MediaType.APPLICATION_JSON).body(body));
	}

	private JsonNode read(RestClient.RequestHeadersSpec<?> request) {
		if (!token.isBlank()) {
			request.headers(headers -> headers.setBearerAuth(token));
		}
		return http.read(request, ErrorCode.AI_SERVER_ERROR, ErrorCode.AI_SERVER_TIMEOUT, ErrorCode.INVALID_AI_RESPONSE);
	}

	private URI uri(String path) {
		if (base.isBlank()) {
			throw new BusinessException(ErrorCode.AI_SERVER_ERROR);
		}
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
