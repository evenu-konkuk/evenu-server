package com.evenu.evenu_server.external;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

@RestController
@Tag(name = "Place")
class PlaceController {

	private final ExternalHttp http;
	private final String keywordUrl;
	private final String key;

	PlaceController(ExternalHttp http,
			@Value("${evenu.kakao-map.keyword-url:https://dapi.kakao.com/v2/local/search/keyword.json}") String keywordUrl,
			@Value("${KAKAO_MAP_REST_API_KEY:}") String key) {
		this.http = http;
		this.keywordUrl = keywordUrl;
		this.key = key;
	}

	@GetMapping("/api/v1/places/search")
	@Operation(summary = "카카오 키워드 장소 검색")
	PlaceList search(@RequestParam(name = "query", required = false) String input) {
		String query = input == null ? "" : input.strip();
		if (query.isEmpty() || query.codePointCount(0, query.length()) > 100) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "검색어는 1~100자여야 합니다.");
		}
		if (key.isBlank()) {
			throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		}
		URI uri = UriComponentsBuilder.fromUriString(keywordUrl).queryParam("query", "{query}")
				.encode().buildAndExpand(query).toUri();
		JsonNode response = http.read(http.client().get().uri(uri).header(HttpHeaders.AUTHORIZATION, "KakaoAK " + key),
				ErrorCode.PLACE_API_ERROR, ErrorCode.PLACE_API_TIMEOUT);
		if (!response.path("documents").isArray()) {
			throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		}
		var places = new ArrayList<Place>();
		for (JsonNode item : response.path("documents")) {
			try {
				places.add(new Place(text(item, "id"), text(item, "place_name"), text(item, "category_name"),
						text(item, "road_address_name"), text(item, "address_name"),
						coordinate(item, "y", 90), coordinate(item, "x", 180)));
			} catch (NumberFormatException exception) {
				throw new BusinessException(ErrorCode.PLACE_API_ERROR);
			}
		}
		return new PlaceList(places);
	}

	private static BigDecimal coordinate(JsonNode item, String name, int limit) {
		var value = new BigDecimal(text(item, name));
		if (value.abs().compareTo(BigDecimal.valueOf(limit)) > 0) {
			throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		}
		return value;
	}

	private static String text(JsonNode item, String name) {
		JsonNode value = item.path(name);
		if (!value.isString()) {
			throw new BusinessException(ErrorCode.PLACE_API_ERROR);
		}
		return value.stringValue();
	}

	record PlaceList(List<Place> places) {
	}

	record Place(@JsonProperty("place_id") String id, @JsonProperty("place_name") String name,
			@JsonProperty("category_name") String category, @JsonProperty("road_address") String roadAddress,
			String address, BigDecimal lat, BigDecimal lng) {
	}
}
