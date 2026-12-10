package com.evenu.evenu_server.meeting;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiRecommendationClientTests {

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
	void distinguishesConnectionRefusal() throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var ai = client(server, 3000);
		server.start();
		server.stop(0);

		expectFailure(ai, ErrorCode.AI_CONNECTION_FAILED);
	}

	@Test
	void distinguishesTimeout() throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ai/v1/health", exchange -> {
			try (exchange) {
				Thread.sleep(600);
				exchange.sendResponseHeaders(503, -1);
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
		});
		server.start();
		try {
			expectFailure(client(server, 150), ErrorCode.AI_SERVER_TIMEOUT);
		} finally {
			server.stop(0);
		}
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
