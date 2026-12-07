package com.evenu.evenu_server.meeting;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import com.evenu.evenu_server.external.ExternalHttp;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AiRecommendationClientTests {

	@Test
	void readsHealthWithConfiguredAuthentication() throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ai/v1/health", exchange -> {
			try (exchange) {
				if (!"GET".equals(exchange.getRequestMethod())
						|| !"Bearer stub-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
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
			var ai = new AiRecommendationClient(new ExternalHttp(3000), "http://127.0.0.1:" + server.getAddress().getPort(), "stub-token");
			assertThat(ai.health()).isEqualTo(new AiRecommendationClient.Health("v1", "w1", 20));
		} finally {
			server.stop(0);
		}
	}
}
