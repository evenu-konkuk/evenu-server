package com.evenu.evenu_server.meeting;

import java.net.InetSocketAddress;
import java.net.http.HttpConnectTimeoutException;
import java.util.Map;
import java.nio.charset.StandardCharsets;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(OutputCaptureExtension.class)
class AiRecommendationClientTests {

	private static final String CALCULATION_ID = "9d465a5a-6a90-4b0b-b566-546c295cbf42";


	@Test
	void readsHealthWithConfiguredAuthentication() throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ai/v1/health", exchange -> {
			try (exchange) {
				if (!"GET".equals(exchange.getRequestMethod())
						|| !"stub-key".equals(exchange.getRequestHeaders().getFirst("X-API-KEY"))
						|| exchange.getRequestHeaders().containsKey("Authorization")) {
					exchange.sendResponseHeaders(403, -1);
					return;
				}
				byte[] body = """
						{"status":"ok","algorithm_version":"v1","weights_version":"w1","hub_count":20}
						""".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();
		try {
			var ai = new AiRecommendationClient(new ExternalHttp(3000), "http://127.0.0.1:" + server.getAddress().getPort(), "stub-key");
			assertThat(ai.health()).isEqualTo(new AiRecommendationClient.Health("v1", "w1", 20));
		} finally {
			server.stop(0);
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {401, 403})
	void mapsUpstreamAuthenticationFailure(int status) throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ai/v1/health", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(status, -1);
			}
		});
		server.start();
		try {
			expectFailure(client(server, 3000), ErrorCode.AI_AUTHENTICATION_FAILED);
		} finally {
			server.stop(0);
		}
	}

	@Test
	void distinguishesConnectionRefusal(CapturedOutput output) throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var ai = client(server, 3000);
		server.start();
		server.stop(0);

		assertThatThrownBy(() -> ai.candidates(CALCULATION_ID, Map.of("fixture", "private-request-marker")))
				.isInstanceOfSatisfying(BusinessException.class, failure -> assertThat(failure.code()).isEqualTo(ErrorCode.AI_CONNECTION_FAILED));
		assertThat(output.getAll()).containsPattern(trace("candidates") + "failure error_code=AI_CONNECTION_FAILED reason=AI_CONNECTION_FAILED")
				.doesNotContain("private-request-marker", "stub-key");
	}

	@Test
	void distinguishesTimeout(CapturedOutput output) throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ai/v1/recommend", exchange -> {
			try (exchange) {
				Thread.sleep(600);
				exchange.sendResponseHeaders(503, -1);
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
		});
		server.start();
		try {
			var ai = client(server, 150);
			assertThatThrownBy(() -> ai.recommend(CALCULATION_ID, Map.of("fixture", "private-request-marker"), RouteTimeBasis.UNSCHEDULED))
					.isInstanceOfSatisfying(BusinessException.class, failure -> assertThat(failure.code()).isEqualTo(ErrorCode.AI_SERVER_TIMEOUT));
			assertThat(output.getAll()).containsPattern(trace("recommend") + "failure error_code=AI_SERVER_TIMEOUT reason=RESPONSE_TIMEOUT")
					.doesNotContain("private-request-marker", "stub-key");
		} finally {
			server.stop(0);
		}
	}

	@Test
	void logsSuccessfulCandidateCallWithoutPayload(CapturedOutput output) throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ai/v1/candidates", exchange -> {
			try (exchange) {
				exchange.getRequestBody().readAllBytes();
				byte[] body = "{\"fixture\":\"private-response-marker\"}".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();
		try {
			var response = client(server, 3000).candidates(CALCULATION_ID, Map.of("fixture", "private-request-marker"));
			assertThat(response.path("fixture").asString()).isEqualTo("private-response-marker");
			assertThat(output.getAll()).containsPattern(trace("candidates") + "success")
					.doesNotContain("private-request-marker", "private-response-marker", "stub-key");
		} finally {
			server.stop(0);
		}
	}

	@Test
	void preservesTimeoutErrorCodeWhileClassifyingConnectTimeout() {
		var response = org.mockito.Mockito.mock(RestClient.ResponseSpec.class);
		org.mockito.Mockito.when(response.body(JsonNode.class)).thenThrow(new ResourceAccessException(
				"private transport diagnostic", new HttpConnectTimeoutException("private transport diagnostic")));

		assertThatThrownBy(() -> new ExternalHttp(3000).read(response, ErrorCode.AI_SERVER_ERROR,
				ErrorCode.AI_SERVER_TIMEOUT, ErrorCode.INVALID_AI_RESPONSE, ErrorCode.AI_CONNECTION_FAILED))
				.isInstanceOfSatisfying(ExternalHttp.Timeout.class, failure -> {
					assertThat(failure.kind()).isEqualTo(ExternalHttp.TimeoutKind.CONNECT_TIMEOUT);
					assertThat(failure.code()).isEqualTo(ErrorCode.AI_SERVER_TIMEOUT);
					assertThat(failure.getCause()).isNull();
				});
	}

	private static String trace(String stage) {
		return "ai_call calculation_id=" + CALCULATION_ID + " stage=" + stage + " elapsed_ms=[0-9]+ outcome=";
	}

	@Test
	void rejectsMissingKeyBeforeNetworkCall() {
		var ai = new AiRecommendationClient(new ExternalHttp(3000), "http://127.0.0.1:1", "");
		expectFailure(ai, ErrorCode.AI_AUTHENTICATION_FAILED);
	}

	private static AiRecommendationClient client(HttpServer server, int timeoutMs) {
		return new AiRecommendationClient(new ExternalHttp(timeoutMs), "http://127.0.0.1:" + server.getAddress().getPort(), "stub-key");
	}

	private static void expectFailure(AiRecommendationClient client, ErrorCode code) {
		assertThatThrownBy(client::health).isInstanceOfSatisfying(BusinessException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}
}
