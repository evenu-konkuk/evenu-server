package com.evenu.evenu_server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
		"evenu.calculation.worker-enabled=true", "evenu.calculation.poll-ms=80",
		"evenu.external.timeout-ms=1200",
		"spring.datasource.url=jdbc:h2:mem:evenu-calculation-test;MODE=MySQL"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CalculationApiTests {

	private static final String CALCULATIONS = "/api/v1/meetings/{id}/calculations";
	private static final String RESULTS = "/api/v1/meetings/{id}/recommendations";
	private static final String SEARCH = "/api/v1/places/search";
	private static final String PASSWORD = "testPassword123";
	private static final JsonMapper STUB_JSON = JsonMapper.builder().build();
	private static final HttpServer STUB = stub();
	private static final java.util.concurrent.ExecutorService STUB_THREADS = Executors.newVirtualThreadPerTaskExecutor();
	private static volatile String mode;
	private static volatile CountDownLatch waiting;
	private static volatile CountDownLatch release;
	private static volatile JsonNode recommendRequest;

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JsonMapper json;
	@MockitoBean StringRedisTemplate redis;

	@DynamicPropertySource
	static void endpoints(DynamicPropertyRegistry registry) {
		if (STUB.getExecutor() == null) {
			STUB.setExecutor(STUB_THREADS);
			STUB.start();
		}
		String root = "http://127.0.0.1:" + STUB.getAddress().getPort();
		registry.add("EVENU_AI_BASE_URL", () -> root);
		registry.add("EVENU_ARRIVAL_ROUTE_URL", () -> root + "/routes");
		registry.add("evenu.kakao-map.keyword-url", () -> root + "/places");
		registry.add("KAKAO_MAP_REST_API_KEY", () -> "stub-map-key");
	}

	@BeforeEach
	void setup() {
		mode = "normal";
		waiting = new CountDownLatch(1);
		release = new CountDownLatch(1);
		recommendRequest = null;
	}

	@AfterAll
	static void closeServer() {
		STUB.stop(0);
		STUB_THREADS.shutdownNow();
	}

	@Test
	void placesUseKakaoContractAndSanitizeUpstreamErrors() throws Exception {
		mvc.perform(get(SEARCH).param("query", " ")).andExpect(status().is(422));
		mvc.perform(get(SEARCH).param("query", "건대 & 역")).andExpect(status().isOk())
				.andExpect(jsonPath("$.places[0].place_id").value("123"))
				.andExpect(jsonPath("$.places[0].lat").value(37.5))
				.andExpect(jsonPath("$.places[0].lng").value(127.1))
				.andExpect(jsonPath("$.places[0].phone").doesNotExist());
		mode = "place_error";
		mvc.perform(get(SEARCH).param("query", "실패")).andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.error_code").value("PLACE_API_ERROR"))
				.andExpect(result -> assertThat(result.getResponse().getContentAsString()).doesNotContain("sensitive"));
		mode = "place_timeout";
		mvc.perform(get(SEARCH).param("query", "지연")).andExpect(status().isGatewayTimeout())
				.andExpect(jsonPath("$.error_code").value("PLACE_API_TIMEOUT"));
	}

	@Test
	void requiresHostEnoughOriginsAndConsent() throws Exception {
		var fixture = room(1);
		begin(fixture, fixture.member(), true).andExpect(status().isForbidden());
		begin(fixture, fixture.host(), true).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("NOT_ENOUGH_PARTICIPANTS"));
		var another = room(2);
		begin(another, another.host(), false).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("INCOMPLETE_PARTICIPANTS"));
		jdbc.update("UPDATE meetings SET status='CONFIRMED' WHERE id=?", another.id());
		begin(another, another.host(), true).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("INVALID_MEETING_STATE"));
	}

	@Test
	void runsAsyncAndPublishesLatestResultOnlyToParticipants() throws Exception {
		var r = room(2);
		mvc.perform(get(RESULTS, r.id()).session(r.host())).andExpect(status().isNotFound());
		String first = start(r);
		await(r, first, "COMPLETED");
		mvc.perform(get(RESULTS, r.id()).session(r.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.calculation_id").value(first))
				.andExpect(jsonPath("$.algorithm_version").value("v1"))
				.andExpect(jsonPath("$.recommendations[0].participant_times.length()").value(2))
				.andExpect(jsonPath("$.recommendations[0].participant_times[0].label").value("A"));
		assertThat(recommendRequest.path("purposes").get(0).stringValue()).isEqualTo("식사");
		assertThat(recommendRequest.path("candidates").get(0).path("user_results").get(0).path("waiting_time").intValue())
				.isEqualTo(120);

		mvc.perform(patch("/api/v1/meetings/{id}", r.id()).session(r.host()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"purposes\":[\"CAFE\"]}")).andExpect(status().isNoContent());
		mvc.perform(get(RESULTS, r.id()).session(r.host())).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("RECOMMENDATIONS_STALE"));
		mode = "blocked";
		String second = start(r);
		try {
			assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
			begin(r, r.host(), true).andExpect(status().isConflict())
					.andExpect(jsonPath("$.error_code").value("CALCULATION_IN_PROGRESS"));
			mvc.perform(get(RESULTS, r.id()).session(r.host())).andExpect(status().isConflict())
					.andExpect(jsonPath("$.error_code").value("CALCULATION_IN_PROGRESS"));
		} finally {
			release.countDown();
		}
		await(r, second, "COMPLETED");
		assertThat(second).isNotEqualTo(first);
		mvc.perform(get(RESULTS, r.id()).session(r.host())).andExpect(jsonPath("$.calculation_id").value(second));
		var other = room(2);
		mvc.perform(get(CALCULATIONS + "/{calculation}", other.id(), second).session(other.host()))
				.andExpect(status().isNotFound());
		mvc.perform(get(RESULTS, r.id()).session(other.host())).andExpect(status().isForbidden());
	}

	@ParameterizedTest
	@CsvSource({
		"ai_error, AI_SERVER_ERROR",
		"ai_timeout, AI_SERVER_TIMEOUT",
		"empty, NO_CANDIDATES",
		"invalid, INVALID_AI_RESPONSE",
		"route_error, ROUTE_API_ERROR",
		"route_timeout, ROUTE_API_TIMEOUT",
		"route_missing_wait, ROUTE_API_ERROR",
		"route_wrong_arrival, ROUTE_API_ERROR",
		"no_route, NO_AVAILABLE_CANDIDATE"
	})
	void failedJobsReturnToWaitingAndDropTheirPrivateSnapshot(String behavior, String error) throws Exception {
		mode = behavior;
		var fixture = room(2);
		String id = start(fixture);
		assertThat(await(fixture, id, "FAILED").path("error_code").stringValue()).isEqualTo(error);
		assertThat(jdbc.queryForObject("SELECT status FROM meetings WHERE id=?", String.class, fixture.id())).isEqualTo("WAITING");
		assertThat(jdbc.queryForObject("SELECT snapshot FROM meeting_calculations WHERE calculation_id=?", String.class, id))
				.isNull();
		mvc.perform(get(RESULTS, fixture.id()).session(fixture.host())).andExpect(status().isNotFound());
	}

	@Test
	void deadlineRecoveryRejectsALateCompletionAndAllowsRetry() throws Exception {
		mode = "blocked";
		var fixture = room(2);
		String first = start(fixture);
		try {
			assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
			jdbc.update("UPDATE meeting_calculations SET deadline_at=? WHERE calculation_id=?",
					LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1), first);
		} finally {
			release.countDown();
		}
		assertThat(await(fixture, first, "FAILED").path("error_code").stringValue()).isEqualTo("CALCULATION_TIMEOUT");
		mode = "normal";
		String second = start(fixture);
		await(fixture, second, "COMPLETED");
		mvc.perform(get(RESULTS, fixture.id()).session(fixture.host())).andExpect(jsonPath("$.calculation_id").value(second));
	}

	private ResultActions begin(Fixture fixture, MockHttpSession caller, boolean exclude) throws Exception {
		return mvc.perform(post(CALCULATIONS, fixture.id()).session(caller).contentType(MediaType.APPLICATION_JSON)
				.content("{\"exclude_incomplete_participants\":%s}".formatted(exclude)));
	}

	private String start(Fixture fixture) throws Exception {
		return json.readTree(begin(fixture, fixture.host(), true).andExpect(status().isAccepted())
				.andExpect(jsonPath("$.stage").value("CHECKING_ORIGINS"))
				.andReturn().getResponse().getContentAsString()).path("calculation_id").stringValue();
	}

	private JsonNode await(Fixture fixture, String id, String expected) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
		while (System.nanoTime() < deadline) {
			JsonNode result = json.readTree(mvc.perform(get(CALCULATIONS + "/{calculation}", fixture.id(), id)
					.session(fixture.member())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			if (expected.equals(result.path("status").stringValue())) {
				return result;
			}
			if (!"RUNNING".equals(result.path("status").stringValue())) {
				throw new AssertionError("Unexpected final calculation state: " + result);
			}
			Thread.sleep(60);
		}
		throw new AssertionError("Calculation did not reach " + expected);
	}

	private Fixture room(int complete) throws Exception {
		var host = user("방장");
		var member = user("회원");
		var pending = user("미입력");
		String code = UUID.randomUUID().toString().replace("-", "");
		jdbc.update("""
				INSERT INTO meetings(host_user_id,name,capacity,meeting_at,status,invite_code)
				VALUES (?,'약속',4,?,'WAITING',?)
				""", host.getId(), LocalDateTime.now(ZoneOffset.UTC).plusDays(1), code);
		long id = jdbc.queryForObject("SELECT id FROM meetings WHERE invite_code=?", Long.class, code);
		jdbc.update("INSERT INTO meeting_purposes(meeting_id,purpose) VALUES (?,'MEAL')", id);
		insertParticipant(id, host.getId(), "A", "방장", true);
		insertParticipant(id, member.getId(), "B", "회원", complete == 2);
		insertParticipant(id, pending.getId(), "C", "미입력", false);
		return new Fixture(id, login(host), login(member));
	}

	private void insertParticipant(long id, long user, String label, String nickname, boolean completed) {
		jdbc.update("""
				INSERT INTO meeting_participants(meeting_id,user_id,label,nickname,origin_status) VALUES (?,?,?,?,?)
				""", id, user, label, nickname, completed ? "COMPLETED" : "PENDING");
		if (completed) {
			jdbc.update("""
					INSERT INTO participant_origins(participant_id,place_name,address,lat,lng)
					SELECT id,'역','주소',37.5,127.1 FROM meeting_participants WHERE meeting_id=? AND user_id=?
					""", id, user);
		}
	}

	private User user(String nickname) {
		return users.save(new User(nickname, UUID.randomUUID() + "@example.test", encoder.encode(PASSWORD), true, true, false));
	}

	private MockHttpSession login(User user) throws Exception {
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(user.getEmail(), PASSWORD)))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	private static HttpServer stub() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/places", exchange -> {
				if ("place_timeout".equals(mode)) {
					sleep();
				}
				if ("place_error".equals(mode) || !"KakaoAK stub-map-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
					reply(exchange, 500, Map.of("detail", "sensitive"));
					return;
				}
				reply(exchange, 200, Map.of("documents", java.util.List.of(Map.of("id", "123", "place_name", "역",
						"category_name", "지하철", "road_address_name", "", "address_name", "주소",
						"x", "127.1", "y", "37.5", "phone", "sensitive"))));
			});
			server.createContext("/ai/v1/candidates", exchange -> {
				JsonNode body = read(exchange);
				if ("ai_timeout".equals(mode)) {
					sleep();
				}
				if ("ai_error".equals(mode)) {
					reply(exchange, 503, Map.of("detail", "sensitive"));
					return;
				}
				var candidates = switch (mode) {
					case "empty" -> java.util.List.of();
					case "invalid" -> java.util.List.of(Map.of("candidate_id", "incomplete"));
					default -> java.util.List.of(Map.of("candidate_id", "hub1", "place_name", "역",
							"hub_type", "대학가형", "lat", 37.5, "lng", 127.1));
				};
				reply(exchange, 200, Map.of("meeting_id", body.path("meeting_id").stringValue(), "candidates", candidates));
			});
			server.createContext("/routes", exchange -> {
				JsonNode body = read(exchange);
				String behavior = mode;
				if ("route_timeout".equals(behavior)) {
					sleep();
				}
				if ("blocked".equals(behavior)) {
					waiting.countDown();
					try {
						release.await(1500, TimeUnit.MILLISECONDS);
					} catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
					}
				}
				if ("route_error".equals(behavior)) {
					reply(exchange, 502, Map.of("detail", "sensitive"));
					return;
				}
				if ("no_route".equals(behavior)) {
					reply(exchange, 200, Map.of("status", "no_route"));
					return;
				}
				var route = new java.util.HashMap<String, Object>(Map.of("status", "ok",
						"arrive_at", body.path("arrive_at").stringValue(), "distance", 3000, "total_time", 1000,
						"moving_time", 700, "waiting_time", 120, "walking_time", 180, "transfer_count", 1));
				if ("route_missing_wait".equals(behavior)) {
					route.remove("waiting_time");
				}
				if ("route_wrong_arrival".equals(behavior)) {
					route.put("arrive_at", "2000-01-01T12:00:00Z");
				}
				reply(exchange, 200, route);
			});
			server.createContext("/ai/v1/recommend", exchange -> {
				JsonNode body = read(exchange);
				recommendRequest = body;
				var times = new ArrayList<Map<String, Object>>();
				for (JsonNode route : body.path("candidates").get(0).path("user_results")) {
					times.add(Map.of("user_id", route.path("user_id").stringValue(), "total_time_min", 16.6,
							"perceived_time_min", 20));
				}
				reply(exchange, 200, Map.of("meeting_id", body.path("meeting_id").stringValue(),
						"algorithm_version", "v1", "weights_version", "w1",
						"top_recommendations", java.util.List.of(Map.of(
								"rank", 1, "candidate_id", "hub1", "label_type", "fairest", "label", "공평",
								"metrics", Map.of("avg_total_time_min", 16.6, "max_gap_min", 0, "avg_transfer_count", 1),
								"user_breakdown", times, "reason", "이동 부담이 비슷합니다.", "reason_source", "template"))));
			});
			return server;
		} catch (IOException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static JsonNode read(HttpExchange exchange) throws IOException {
		return STUB_JSON.readTree(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
	}

	private static void reply(HttpExchange exchange, int status, Object body) throws IOException {
		try (exchange) {
			byte[] bytes = STUB_JSON.writeValueAsBytes(body);
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length);
			exchange.getResponseBody().write(bytes);
		}
	}

	private static void sleep() {
		try {
			Thread.sleep(1700);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	private record Fixture(long id, MockHttpSession host, MockHttpSession member) {
	}
}
