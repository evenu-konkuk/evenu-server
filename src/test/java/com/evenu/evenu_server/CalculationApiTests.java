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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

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
	private static volatile JsonNode candidatesRequest;

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JsonMapper json;
	@Autowired PlatformTransactionManager transactions;
	@MockitoBean StringRedisTemplate redis;

	@DynamicPropertySource
	static void endpoints(DynamicPropertyRegistry registry) {
		if (STUB.getExecutor() == null) {
			STUB.setExecutor(STUB_THREADS);
			STUB.start();
		}
		String root = "http://127.0.0.1:" + STUB.getAddress().getPort();
		registry.add("EVENU_AI_BASE_URL", () -> root);
		registry.add("EVENU_AI_API_KEY", () -> "fixture-ai-key");
		registry.add("EVENU_ARRIVAL_ROUTE_URL", () -> root + "/routes");
		registry.add("EVENU_ARRIVAL_ROUTE_DETAIL_URL", () -> root + "/details");
		registry.add("evenu.kakao-map.transit-url", () -> root + "/v2/routing/publictraffic");
		registry.add("evenu.kakao-map.category-url", () -> root + "/nearby");
		registry.add("evenu.kakao-map.keyword-url", () -> root + "/places");
		registry.add("KAKAO_MAP_REST_API_KEY", () -> "stub-map-key");
	}

	@BeforeEach
	void setup() {
		mode = "normal";
		waiting = new CountDownLatch(1);
		release = new CountDownLatch(1);
		recommendRequest = null;
		candidatesRequest = null;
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
		mvc.perform(patch("/api/v1/meetings/{id}", r.id()).session(r.host()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"purposes\":[\"MEAL\",\"CAFE\",\"DRINK\",\"STUDY\",\"ACTIVITY\"]}"))
				.andExpect(status().isNoContent());
		mode = "top_three";
		String first = start(r);
		await(r, first, "COMPLETED");
		mvc.perform(get(RESULTS, r.id()).session(r.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.calculation_id").value(first))
				.andExpect(jsonPath("$.algorithm_version").value("v1"))
				.andExpect(jsonPath("$.recommendations.length()").value(3))
				.andExpect(jsonPath("$.recommendations[0].lat").value(37.5))
				.andExpect(jsonPath("$.recommendations[0].lng").value(127.1))
				.andExpect(jsonPath("$.recommendations[0].transit_lines[0]").value("2호선"))
				.andExpect(jsonPath("$.recommendations[0].metrics.avg_total_time_min").value(16.6))
				.andExpect(jsonPath("$.recommendations[0]._cost").doesNotExist())
				.andExpect(jsonPath("$.recommendations[0].participant_times.length()").value(2))
				.andExpect(jsonPath("$.recommendations[0].participant_times[0].label").value("A"));
		assertThat(candidatesRequest.path("calculation_id").stringValue()).isEqualTo(first);
		assertThat(recommendRequest.path("calculation_id").stringValue()).isEqualTo(first);
		assertThat(candidatesRequest.path("meeting_id").stringValue()).isEqualTo(Long.toString(r.id()));
		assertThat(recommendRequest.path("meeting_id").stringValue()).isEqualTo(Long.toString(r.id()));
		assertThat(candidatesRequest.path("max_candidates").intValue()).isEqualTo(8);
		assertThat(candidatesRequest.path("users").size()).isEqualTo(2);
		var route = recommendRequest.path("candidates").get(0).path("user_results").get(0);
		assertThat(route.path("user_id").stringValue()).isEqualTo(candidatesRequest.path("users").get(0).path("user_id").stringValue());
		assertThat(route.path("distance").intValue()).isEqualTo(3000);
		assertThat(route.path("total_time").intValue()).isEqualTo(1000);
		var purposes = new ArrayList<String>();
		recommendRequest.path("purposes").forEach(purpose -> purposes.add(purpose.stringValue()));
		assertThat(purposes).containsExactlyInAnyOrder("식사", "카페", "술자리", "스터디", "놀거리");
		assertThat(recommendRequest.path("candidates").get(0).path("user_results").get(0).path("waiting_time").intValue())
				.isEqualTo(120);

		mvc.perform(patch("/api/v1/meetings/{id}", r.id()).session(r.host()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"purposes\":[\"ANY\"]}")).andExpect(status().isNoContent());
		mvc.perform(get(RESULTS, r.id()).session(r.host())).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("RECOMMENDATIONS_STALE"));
		mvc.perform(get(RESULTS + "/hub1/routes", r.id()).session(r.host())).andExpect(status().isConflict())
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
		assertThat(recommendRequest.path("purposes").get(0).stringValue()).isEqualTo("상관없음");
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
		"ai_422, AI_SERVER_ERROR",
		"rank_500, AI_SERVER_ERROR",
		"rank_timeout, AI_SERVER_TIMEOUT",
		"wrong_candidate_calculation, INVALID_AI_RESPONSE",
		"wrong_calculation, INVALID_AI_RESPONSE",
		"wrong_meeting, INVALID_AI_RESPONSE",
		"unknown_candidate, INVALID_AI_RESPONSE",
		"unknown_user, INVALID_AI_RESPONSE",
		"missing_scores, INVALID_AI_RESPONSE",
		"empty_recommendation, NO_AVAILABLE_CANDIDATE",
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
	void scoresUnscheduledRoutesAndUsesTheStoredBasisForDetails() throws Exception {
		mode = "unscheduled_top_three";
		var fixture = room(2);
		String id = startUnscheduled(fixture);
		await(fixture, id, "COMPLETED");
		assertThat(recommendRequest.path("candidates").size()).isEqualTo(3);
		for (var candidate : recommendRequest.path("candidates")) {
			assertThat(candidate.path("user_results").size()).isEqualTo(2);
			for (var route : candidate.path("user_results")) {
				assertThat(route.path("waiting_time").isNull()).isTrue();
				assertThat(route.has("arrive_at")).isFalse();
				assertThat(route.path("total_time").intValue()).isEqualTo(2100);
				assertThat(route.path("distance").intValue()).isEqualTo(5013);
				assertThat(route.path("walking_time").intValue()).isEqualTo(241);
				assertThat(route.path("moving_time").intValue()).isEqualTo(1321);
				assertThat(route.path("transfer_count").intValue()).isEqualTo(1);
			}
		}
		mvc.perform(get(RESULTS, fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.time_basis").value("UNSCHEDULED"))
				.andExpect(jsonPath("$.recommendations.length()").value(3));
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.time_basis").value("UNSCHEDULED"))
				.andExpect(jsonPath("$.routes[0].walking_time_min").value(4.02))
				.andExpect(jsonPath("$.routes[0].segments[0].type").value("WALK"))
				.andExpect(jsonPath("$.routes[0].segments[0].duration_min").value(4.02))
				.andExpect(jsonPath("$.routes[0].arrive_at").doesNotExist())
				.andExpect(jsonPath("$.routes[0].waiting_time").doesNotExist())
				.andExpect(jsonPath("$.routes[0].recommended_departure_at").doesNotExist());
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member()).param("time_basis", "ARRIVE_BY"))
				.andExpect(status().is(422));
		String confirmation = "/api/v1/meetings/" + fixture.id() + "/confirmation";
		String shareCode = json.readTree(mvc.perform(post(confirmation).session(fixture.host())
				.contentType(MediaType.APPLICATION_JSON).content("{\"candidate_id\":\"hub1\"}"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("share_code").stringValue();
		mvc.perform(get("/api/v1/public/results/{code}", shareCode)).andExpect(status().isOk())
				.andExpect(jsonPath("$.time_basis").value("UNSCHEDULED"));
		mvc.perform(delete(confirmation).session(fixture.host())).andExpect(status().isOk());
		mvc.perform(patch("/api/v1/meetings/{id}", fixture.id()).session(fixture.host()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"purposes\":[\"CAFE\"]}")).andExpect(status().isNoContent());
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("RECOMMENDATIONS_STALE"));
	}

	@Test
	void unscheduledDetailDistinguishesMissingWalkingStepsFromReportedZero() throws Exception {
		var fixture = room(2);
		await(fixture, startUnscheduled(fixture), "COMPLETED");

		mode = "kakao_subway_only";
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.routes[0].total_time_min").value(33.10))
				.andExpect(jsonPath("$.routes[0].moving_time_min").value(19))
				.andExpect(jsonPath("$.routes[0].unclassified_time_min").value(14.10))
				.andExpect(jsonPath("$.routes[0].walking_time_min").hasJsonPath())
				.andExpect(jsonPath("$.routes[0].walking_time_min").value(org.hamcrest.Matchers.nullValue()))
				.andExpect(jsonPath("$.routes[0].segments.length()").value(1))
				.andExpect(jsonPath("$.routes[0].segments[0].type").value("SUBWAY"))
				.andExpect(jsonPath("$.routes[0].segments[0].duration_min").value(19));

		mode = "kakao_subway_only_b";
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.routes[0].total_time_min").value(36.60))
				.andExpect(jsonPath("$.routes[0].segments[0].duration_min").value(18))
				.andExpect(jsonPath("$.routes[0].unclassified_time_min").value(18.60))
				.andExpect(jsonPath("$.routes[0].walking_time_min").value(org.hamcrest.Matchers.nullValue()));

		mode = "kakao_zero_walk";
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.routes[0].walking_time_min").value(0))
				.andExpect(jsonPath("$.routes[0].segments[0].type").value("SUBWAY"))
				.andExpect(jsonPath("$.routes[0].segments[1].type").value("WALK"))
				.andExpect(jsonPath("$.routes[0].segments[1].duration_min").value(0));
	}

	@Test
	void unclassifiedTimeUsesRawSecondsAndClampsNegativeDifferences() throws Exception {
		var fixture = room(2);
		await(fixture, startUnscheduled(fixture), "COMPLETED");
		mode = "kakao_rounding";
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.routes[0].unclassified_time_min").value(0.02));
		mode = "kakao_inconsistent_total";
		mvc.perform(get(RESULTS + "/hub1/routes", fixture.id()).session(fixture.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.routes[0].unclassified_time_min").value(0));
	}

	@ParameterizedTest
	@CsvSource({
		"kakao_auth, KAKAO_TRANSIT_AUTHENTICATION_FAILED",
		"kakao_quota, KAKAO_TRANSIT_QUOTA_EXCEEDED",
		"kakao_invalid, KAKAO_TRANSIT_API_ERROR",
		"kakao_no_route, NO_AVAILABLE_CANDIDATE",
		"unscheduled_rejected, AI_UNSCHEDULED_REQUEST_REJECTED"
	})
	void unscheduledFailuresRestoreWaiting(String behavior, String error) throws Exception {
		mode = behavior;
		var fixture = room(2);
		String id = startUnscheduled(fixture);
		assertThat(await(fixture, id, "FAILED").path("error_code").stringValue()).isEqualTo(error);
		assertThat(jdbc.queryForObject("SELECT status FROM meetings WHERE id=?", String.class, fixture.id())).isEqualTo("WAITING");
		assertThat(jdbc.queryForObject("SELECT result FROM meeting_calculations WHERE calculation_id=?", String.class, id)).isNull();
	}

	// Queue a job with the other provider's snapshot in the same transaction as the API request.
	// The worker cannot see the job before the fixture commits.
	private String startUnscheduled(Fixture fixture) {
		return new TransactionTemplate(transactions).execute(transaction -> {
			try {
				String id = start(fixture);
				var snapshot = (tools.jackson.databind.node.ObjectNode) json.readTree(jdbc.queryForObject(
						"SELECT snapshot FROM meeting_calculations WHERE calculation_id=?", String.class, id));
				snapshot.put("timeBasis", "UNSCHEDULED");
				jdbc.update("UPDATE meeting_calculations SET snapshot=? WHERE calculation_id=?", snapshot.toString(), id);
				return id;
			} catch (Exception exception) {
				throw new AssertionError(exception);
			}
		});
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

	@Test
	void resultDetailsAndSharingUseOnlyCurrentAuthorizedData() throws Exception {
		var room = room(2);
		var other = room(2);
		String calculation = start(room);
		await(room, calculation, "COMPLETED");
		String root = "/api/v1/meetings/" + room.id();
		// Simulate a recommendation stored before time_basis was introduced.
		var previousResult = (tools.jackson.databind.node.ObjectNode) json.readTree(jdbc.queryForObject(
				"SELECT result FROM meeting_calculations WHERE meeting_id=?", String.class, room.id()));
		previousResult.remove("time_basis");
		jdbc.update("UPDATE meeting_calculations SET result=? WHERE meeting_id=?", previousResult.toString(), room.id());
		mvc.perform(get(RESULTS, room.id()).session(room.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.time_basis").value("ARRIVE_BY"));
		String detail = root + "/recommendations/hub1";
		String confirmation = root + "/confirmation";
		String selection = "{\"candidate_id\":\"hub1\"}";
		mvc.perform(get(detail + "/routes").session(other.host())).andExpect(status().isForbidden());
		mvc.perform(get(root + "/recommendations/another/routes").session(room.member())).andExpect(status().isNotFound());
		mvc.perform(get(detail + "/routes").session(room.member())).andExpect(status().isOk())
				.andExpect(jsonPath("$.time_basis").value("ARRIVE_BY"))
				.andExpect(jsonPath("$.routes.length()").value(2))
				.andExpect(jsonPath("$.routes[0].fare").value(1400))
				.andExpect(jsonPath("$.routes[0].segments[0].duration_min").value(2))
				.andExpect(jsonPath("$.routes[0].segments[0].raw_geometry").doesNotExist());
		mvc.perform(get(detail + "/routes").session(other.host()).param("time_basis", "UNSCHEDULED"))
				.andExpect(status().isForbidden());
		mvc.perform(get(detail + "/routes").session(room.member()).param("time_basis", "UNSCHEDULED"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.time_basis").value("UNSCHEDULED"))
				.andExpect(jsonPath("$.routes.length()").value(2))
				.andExpect(jsonPath("$.routes[0].total_time_min").value(35))
				.andExpect(jsonPath("$.routes[0].walking_time_min").value(4))
				.andExpect(jsonPath("$.routes[0].moving_time_min").value(22))
				.andExpect(jsonPath("$.routes[0].distance_m").value(5013))
				.andExpect(jsonPath("$.routes[0].transfer_count").value(1))
				.andExpect(jsonPath("$.routes[0].fare").value(1350))
				.andExpect(jsonPath("$.routes[0].segments[1].line").value("76"))
				.andExpect(jsonPath("$.routes[0].segments[1].from").value("출발 정류장"))
				.andExpect(jsonPath("$.routes[0].segments[1].to").value("도착 정류장"))
				.andExpect(jsonPath("$.routes[0].arrive_at").doesNotExist())
				.andExpect(jsonPath("$.routes[0].waiting_time_min").doesNotExist())
				.andExpect(jsonPath("$.routes[0].recommended_departure_at").doesNotExist());
		mode = "kakao_no_route";
		mvc.perform(get(detail + "/routes").session(room.member()).param("time_basis", "UNSCHEDULED"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].status").value("no_route"));
		mode = "kakao_error";
		mvc.perform(get(detail + "/routes").session(room.member()).param("time_basis", "UNSCHEDULED"))
				.andExpect(status().isBadGateway()).andExpect(jsonPath("$.error_code").value("KAKAO_TRANSIT_API_ERROR"));
		mode = "normal";
		String invite = jdbc.queryForObject("SELECT invite_code FROM meetings WHERE id=?", String.class, room.id());
		var guest = mvc.perform(get("/api/v1/invitations/{code}", invite)).andExpect(status().isOk())
				.andReturn().getResponse().getCookie("__Host-EVENU_GUEST");
		var joined = mvc.perform(post("/api/v1/invitations/{code}/participants/guest", invite).cookie(guest)
				.contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"게스트\"}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		mvc.perform(get(detail + "/routes").cookie(guest)).andExpect(status().isOk());
		long guestId = json.readTree(joined).path("participant_id").longValue();
		mvc.perform(delete(root + "/participants/{participant}", guestId).session(room.host())).andExpect(status().isNoContent());
		mvc.perform(get(detail + "/routes").cookie(guest)).andExpect(status().isForbidden());
		mode = "unsupported_detail";
		mvc.perform(get(detail + "/routes").session(room.member())).andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.error_code").value("ROUTE_DETAIL_UNAVAILABLE"));
		mode = "normal";
		mvc.perform(get(detail + "/nearby").session(room.member()).param("category", "RESTAURANT"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.places[0].distance_m").value(200))
				.andExpect(jsonPath("$.places[0].walking_time_min").value(org.hamcrest.Matchers.nullValue()));
		mode = "nearby_error";
		mvc.perform(get(detail + "/nearby").session(room.member()).param("category", "CAFE"))
				.andExpect(status().isBadGateway()).andExpect(jsonPath("$.error_code").value("PLACE_API_ERROR"));
		mvc.perform(post(confirmation).session(room.member()).contentType(MediaType.APPLICATION_JSON).content(selection))
				.andExpect(status().isForbidden());
		mode = "normal";

		var start = new CountDownLatch(1);
		String code;
		try (var workers = Executors.newFixedThreadPool(2)) {
			var first = workers.submit(() -> confirm(start, confirmation, room.host(), selection));
			var second = workers.submit(() -> confirm(start, confirmation, room.host(), selection));
			start.countDown();
			var a = first.get(10, TimeUnit.SECONDS);
			var b = second.get(10, TimeUnit.SECONDS);
			assertThat(java.util.List.of(a.getStatus(), b.getStatus())).containsExactlyInAnyOrder(200, 409);
			code = json.readTree((a.getStatus() == 200 ? a : b).getContentAsString()).path("share_code").stringValue();
		}
		String publicUrl = "/api/v1/public/results/" + code;
		mvc.perform(get(publicUrl)).andExpect(status().isOk())
				.andExpect(jsonPath("$.confirmed_candidate.place_name").value("역"))
				.andExpect(jsonPath("$.recommendations[0].participant_times").doesNotExist())
				.andExpect(jsonPath("$.recommendations[0].candidate_id").doesNotExist());
		var training = jdbc.queryForObject("SELECT training_data FROM meeting_confirmations WHERE meeting_id=? AND valid=TRUE",
				String.class, room.id());
		assertThat(training).contains("meeting_day", "participant_count", "recorded_at", "\"cost\":12")
				.doesNotContain("participant_times", "nickname", "origin");
		mvc.perform(get(root).session(room.member())).andExpect(jsonPath("$.confirmed_candidate.rank").value(1));
		var cancelStart = new CountDownLatch(1);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var first = workers.submit(() -> cancel(cancelStart, confirmation, room.host()));
			var second = workers.submit(() -> cancel(cancelStart, confirmation, room.host()));
			cancelStart.countDown();
			var a = first.get(10, TimeUnit.SECONDS);
			var b = second.get(10, TimeUnit.SECONDS);
			assertThat(java.util.List.of(a.getStatus(), b.getStatus())).containsExactlyInAnyOrder(200, 409);
			assertThat(json.readTree((a.getStatus() == 200 ? a : b).getContentAsString()).path("status").stringValue())
					.isEqualTo("RESULT");
		}
		mvc.perform(get(publicUrl)).andExpect(status().isNotFound());

		String nextCode = json.readTree(mvc.perform(post(confirmation).session(room.host()).contentType(MediaType.APPLICATION_JSON)
				.content(selection)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
				.path("share_code").stringValue();
		assertThat(nextCode).isNotEqualTo(code);
		jdbc.update("UPDATE meetings SET status='PAST', meeting_at=? WHERE id=?",
				LocalDateTime.now(ZoneOffset.UTC).minusDays(1), room.id());
		mvc.perform(get("/api/v1/public/results/{code}", nextCode)).andExpect(status().isOk());
		jdbc.update("UPDATE meetings SET meeting_at=? WHERE id=?", LocalDateTime.now(ZoneOffset.UTC).minusDays(31), room.id());
		mvc.perform(get("/api/v1/public/results/{code}", nextCode)).andExpect(status().isGone());
		mvc.perform(delete(root).session(room.host())).andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/public/results/{code}", nextCode)).andExpect(status().isNotFound());
	}

	@Test
	void sseDeliversCommittedChangesWithoutPrivateFields() throws Exception {
		var room = room(2);
		String root = "/api/v1/meetings/" + room.id();
		mvc.perform(get(root + "/events").accept(MediaType.TEXT_EVENT_STREAM)).andExpect(status().isForbidden());
		var stream = mvc.perform(get(root + "/events").session(room.host()).accept(MediaType.TEXT_EVENT_STREAM))
				.andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
		new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
			try {
				mvc.perform(patch(root).session(room.host()).contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"롤백\"}")).andExpect(status().isNoContent());
			} catch (Exception exception) {
				throw new AssertionError(exception);
			}
			transaction.setRollbackOnly();
		});
		assertThat(stream.getResponse().getContentAsString()).doesNotContain("MEETING_UPDATED");
		mvc.perform(patch(root).session(room.host()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"새 이름\"}")).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT name FROM meetings WHERE id=?", String.class, room.id())).isEqualTo("새 이름");
		assertThat(stream.getResponse().getContentAsString()).contains("event:MEETING_UPDATED").doesNotContain("새 이름", "lat");
		String calculation = start(room);
		await(room, calculation, "COMPLETED");
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
		while (!stream.getResponse().getContentAsString().contains("event:CALCULATION_COMPLETED")
				&& System.nanoTime() < deadline) {
			Thread.sleep(20);
		}
		assertThat(stream.getResponse().getContentAsString()).contains("event:CALCULATION_STARTED",
				"event:CALCULATION_PROGRESS", "event:CALCULATION_COMPLETED");
		mvc.perform(delete(root).session(room.host())).andExpect(status().isNoContent());
		assertThat(stream.getResponse().getContentAsString()).contains("event:MEETING_DELETED");
	}

	private org.springframework.mock.web.MockHttpServletResponse confirm(CountDownLatch start, String url,
			MockHttpSession session, String selection) throws Exception {
		assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
		return mvc.perform(post(url).session(session).contentType(MediaType.APPLICATION_JSON).content(selection))
				.andReturn().getResponse();
	}

	private org.springframework.mock.web.MockHttpServletResponse cancel(CountDownLatch start, String url,
			MockHttpSession session) throws Exception {
		assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
		return mvc.perform(delete(url).session(session)).andReturn().getResponse();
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
				if (!"fixture-ai-key".equals(exchange.getRequestHeaders().getFirst("X-API-KEY"))
						|| exchange.getRequestHeaders().containsKey("Authorization")) {
					reply(exchange, 403, Map.of());
					return;
				}
				JsonNode body = read(exchange);
				candidatesRequest = body;
				if ("ai_timeout".equals(mode)) {
					sleep();
				}
				if ("ai_error".equals(mode) || "ai_422".equals(mode)) {
					reply(exchange, "ai_422".equals(mode) ? 422 : 500, Map.of("detail", "sensitive"));
					return;
				}
				var candidates = switch (mode) {
					case "empty" -> java.util.List.of();
					case "invalid" -> java.util.List.of(Map.of("candidate_id", "incomplete"));
					case "top_three", "unscheduled_top_three" -> java.util.List.of(candidate("hub1"), candidate("hub2"), candidate("hub3"));
					default -> java.util.List.of(candidate("hub1"));
				};
				var response = new java.util.HashMap<String, Object>(Map.of(
						"meeting_id", body.path("meeting_id").stringValue(), "candidates", candidates));
				if ("wrong_candidate_calculation".equals(mode)) {
					response.put("calculation_id", "other-calc");
				}
				reply(exchange, 200, response);
			});
			server.createContext("/v2/routing/publictraffic", exchange -> {
				String query = exchange.getRequestURI().getRawQuery();
				if ("kakao_error".equals(mode) || !"GET".equals(exchange.getRequestMethod())
						|| !"KakaoAK stub-map-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))
						|| query == null || !query.matches("start_x=127[.][0-9]+&start_y=37[.][0-9]+&end_x=127[.]1&end_y=37[.]5")) {
					reply(exchange, 500, Map.of("detail", "sensitive"));
					return;
				}
				if ("kakao_auth".equals(mode) || "kakao_quota".equals(mode)) {
					reply(exchange, "kakao_auth".equals(mode) ? 401 : 429, Map.of());
					return;
				}
				if ("kakao_invalid".equals(mode)) {
					reply(exchange, 200, Map.of("status", "OK", "routes", java.util.List.of(Map.of())));
					return;
				}
				if ("kakao_no_route".equals(mode)) {
					reply(exchange, 200, Map.of("status", "NO_RESULTS"));
					return;
				}
				if (mode.startsWith("kakao_subway_only") || "kakao_zero_walk".equals(mode)) {
					boolean secondExample = "kakao_subway_only_b".equals(mode);
					var steps = new ArrayList<Map<String, Object>>();
					steps.add(Map.of("properties", Map.of("type", "SUBWAY", "time", secondExample ? 1080 : 1140, "distance", 5000)));
					if ("kakao_zero_walk".equals(mode)) {
						steps.add(Map.of("properties", Map.of("type", "WALKING", "time", 0, "distance", 0)));
					}
					reply(exchange, 200, Map.of("status", "OK", "routes", java.util.List.of(Map.of(
							"properties", Map.of("type", "SUBWAY", "totalTime", secondExample ? 2196 : 1986, "totalDistance", 5000, "transfers", 0),
							"steps", steps))));
					return;
				}
				if ("kakao_rounding".equals(mode) || "kakao_inconsistent_total".equals(mode)) {
					var step = Map.of("properties", Map.of("type", "SUBWAY", "time", 1, "distance", 10));
					reply(exchange, 200, Map.of("status", "OK", "routes", java.util.List.of(Map.of(
							"properties", Map.of("type", "SUBWAY", "totalTime", "kakao_rounding".equals(mode) ? 3 : 1,
									"totalDistance", 20, "transfers", 0),
							"steps", java.util.List.of(step, step)))));
					return;
				}
				String walkingSeconds = mode.startsWith("unscheduled") ? "241" : "240";
				String ridingSeconds = mode.startsWith("unscheduled") ? "601" : "600";
				reply(exchange, 200, STUB_JSON.readTree("""
						{"status":"OK","routes":[{
						  "properties":{"type":"BUS_AND_SUBWAY","totalDistance":5013,"totalTime":2100,"transfers":1,"fare":{"value":1350}},
						  "steps":[
						    {"properties":{"type":"WALKING","time":%s,"distance":300}},
						    {"properties":{"type":"BUS","time":%s,"distance":1713,"vehicles":[{"name":"76"}],
						      "stops":[{"name":"출발 정류장"},{"name":"도착 정류장"}]}},
						    {"properties":{"type":"SUBWAY","time":720,"distance":3000}}
						  ]
						}]}
						""".formatted(walkingSeconds, ridingSeconds)));
			});
			server.createContext("/details", exchange -> {
				JsonNode body = read(exchange);
				var route = new java.util.HashMap<String, Object>(Map.of("status", "ok",
						"arrive_at", body.path("arrive_at").stringValue(), "total_time", 900,
						"walking_time", 120, "transfer_count", 1, "fare", 1400,
						"segments", java.util.List.of(Map.of("type", "WALK", "duration", 120, "raw_geometry", "secret"))));
				if ("unsupported_detail".equals(mode)) route.remove("segments");
				reply(exchange, 200, route);
			});
			server.createContext("/nearby", exchange -> {
				if ("nearby_error".equals(mode)) {
					reply(exchange, 502, Map.of("upstream", "secret"));
					return;
				}
				reply(exchange, 200, Map.of("meta", Map.of("total_count", 1), "documents", java.util.List.of(
						Map.of("id", "99", "place_name", "음식점", "category_name", "음식", "place_url", "https://example.test",
								"distance", "200"))));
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
				if (!"fixture-ai-key".equals(exchange.getRequestHeaders().getFirst("X-API-KEY"))
						|| exchange.getRequestHeaders().containsKey("Authorization")) {
					reply(exchange, 403, Map.of());
					return;
				}
				JsonNode body = read(exchange);
				recommendRequest = body;
				if ("unscheduled_rejected".equals(mode)) {
					reply(exchange, 422, Map.of());
					return;
				}
				if ("rank_timeout".equals(mode)) {
					sleep();
				}
				if ("rank_500".equals(mode)) {
					reply(exchange, 500, Map.of("detail", "sensitive"));
					return;
				}
				var recommendations = new ArrayList<Map<String, Object>>();
				if (!"empty_recommendation".equals(mode)) {
					for (JsonNode input : body.path("candidates")) {
						var times = new ArrayList<Map<String, Object>>();
						for (JsonNode route : input.path("user_results")) {
							String user = "unknown_user".equals(mode) && times.isEmpty()
									? "other-user" : route.path("user_id").stringValue();
							times.add(Map.of("user_id", user, "total_time_min", 16.6, "perceived_time_min", 20));
						}
						var row = new java.util.HashMap<String, Object>();
						row.put("rank", recommendations.size() + 1);
						row.put("candidate_id", "unknown_candidate".equals(mode) ? "other-hub" : input.path("candidate_id").stringValue());
						row.put("place_name", "역");
						row.put("hub_type", "대학가형");
						row.put("label_type", "fairest");
						row.put("label", "공평");
						row.put("metrics", Map.of("avg_total_time_min", 16.6, "max_gap_min", 0, "avg_transfer_count", 1));
						row.put("user_breakdown", times);
						row.put("reason", null);
						if (!"missing_scores".equals(mode)) {
							row.put("scores", Map.of("cost", 12, "fairness_score", 95));
						}
						recommendations.add(row);
					}
				}
				reply(exchange, 200, Map.of("meeting_id", "wrong_meeting".equals(mode) ? "0" : body.path("meeting_id").stringValue(),
						"calculation_id", "wrong_calculation".equals(mode) ? "other-calc" : body.path("calculation_id").stringValue(),
						"algorithm_version", "v1", "weights_version", "w1",
						"excluded", java.util.List.of(), "top_recommendations", recommendations));
			});
			return server;
		} catch (IOException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static Map<String, Object> candidate(String id) {
		return Map.of("candidate_id", id, "place_name", "역", "hub_type", "대학가형",
				"lat", 37.5, "lng", 127.1, "transit_lines", java.util.List.of("2호선"));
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
