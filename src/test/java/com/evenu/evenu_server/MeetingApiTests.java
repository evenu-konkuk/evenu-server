package com.evenu.evenu_server;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MeetingApiTests {

	private static final String MEETINGS = "/api/v1/meetings";
	private static final String PASSWORD = "testPassword123";
	private static final ZoneOffset SEOUL_OFFSET = ZoneOffset.ofHours(9);
	private static final String HOST_NAME = "테스트 방장";

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JsonMapper json;
	@MockitoBean StringRedisTemplate redis;

	private long hostId;
	private MockHttpSession session;

	@BeforeEach
	void logInAsHost() throws Exception {
		String email = UUID.randomUUID() + "@example.test";
		hostId = users.save(new User(HOST_NAME, email, encoder.encode(PASSWORD), true, true, false)).getId();
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"%s","password":"%s"}
								""".formatted(email, PASSWORD)))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	@Test
	void createsWaitingMeetingAndRegistersHostAsFirstParticipant() throws Exception {
		OffsetDateTime meetingAt = futureMeetingAt();
		var response = create(body("\"금요일 약속\"", "4", meetingAt.toString(), "[\"MEAL\",\"DRINK\"]"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.meeting_id").isNumber())
				.andExpect(jsonPath("$.name").value("금요일 약속"))
				.andExpect(jsonPath("$.status").value("WAITING"))
				.andExpect(jsonPath("$.invite_code").value(matchesPattern("[0-9a-f]{32}")))
				.andReturn().getResponse();
		var created = json.readTree(response.getContentAsString());
		long id = created.get("meeting_id").longValue();
		String code = created.get("invite_code").stringValue();
		assertThat(created.get("invite_url").stringValue()).isEqualTo("/r/" + code);

		jdbc.queryForObject("SELECT * FROM meetings WHERE id = ?", (row, index) -> {
			assertThat(row.getLong("host_user_id")).isEqualTo(hostId);
			assertThat(row.getInt("capacity")).isEqualTo(4);
			assertThat(row.getObject("meeting_at", LocalDateTime.class))
					.isEqualTo(meetingAt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());
			assertThat(row.getString("status")).isEqualTo("WAITING");
			assertThat(row.getString("invite_code")).isEqualTo(code);
			return id;
		}, id);
		assertThat(jdbc.queryForList("SELECT purpose FROM meeting_purposes WHERE meeting_id = ?", String.class, id))
				.containsExactlyInAnyOrder("MEAL", "DRINK");
		assertThat(jdbc.query("SELECT * FROM meeting_participants WHERE meeting_id = ?", (row, index) -> {
			assertThat(row.getLong("user_id")).isEqualTo(hostId);
			assertThat(row.getString("nickname")).isEqualTo(HOST_NAME);
			assertThat(row.getString("origin_status")).isEqualTo("PENDING");
			return row.getString("label");
		}, id)).containsExactly("A");
	}

	@Test
	void anonymousRequestIsRejectedEvenWithoutABody() throws Exception {
		mvc.perform(post(MEETINGS).contentType(MediaType.APPLICATION_JSON))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error_code").value("UNAUTHORIZED"));
	}

	@Test
	void defaultsNameFromDateInProvidedOffsetAndAcceptsCapacityBounds() throws Exception {
		OffsetDateTime local = futureMeetingAt();
		String expected = "%d월 %d일 약속".formatted(local.getMonthValue(), local.getDayOfMonth());
		create(body("\"   \"", "2", local.toString(), "[\"ANY\"]"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.name").value(expected));
		create(body("null", "10", local.toString(), "[\"STUDY\"]").replace("\"name\":null,", ""))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.name").value(expected));
	}

	@ParameterizedTest
	@MethodSource("invalidRequests")
	void invalidRequestsDoNotCreateMeetings(String request) throws Exception {
		create(request).andExpect(status().is(422)).andExpect(jsonPath("$.error_code").value("INVALID_REQUEST"));
		assertThat(countMeetings()).isZero();
	}

	private static Stream<Arguments> invalidRequests() {
		String future = futureMeetingAt().toString();
		String purposes = "[\"MEAL\"]";
		return Stream.of(
				Arguments.of(body("null", "1", future, purposes)),
				Arguments.of(body("null", "11", future, purposes)),
				Arguments.of(body("null", "2.5", future, purposes)),
				Arguments.of(body("null", "null", future, purposes)),
				Arguments.of(body("\"" + "가".repeat(21) + "\"", "4", future, purposes)),
				Arguments.of(body("null", "4", "2000-01-01T00:00:00+09:00", purposes)),
				Arguments.of(body("null", "4", futureMeetingAt().toLocalDateTime().toString(), purposes)),
				Arguments.of(body("null", "4", future, "[\"ANY\",\"CAFE\"]")),
				Arguments.of(body("null", "4", future, "[\"UNKNOWN\"]")),
				Arguments.of(body("null", "4", future, "[]")));
	}

	@Test
	void participantInsertFailureRollsBackMeetingAndPurposes() throws Exception {
		jdbc.execute("ALTER TABLE meeting_participants ADD CONSTRAINT ck_test_host CHECK (user_id <> " + hostId + ")");
		try {
			long purposeRows = jdbc.queryForObject("SELECT COUNT(*) FROM meeting_purposes", Long.class);
			String request = body("null", "4", futureMeetingAt().toString(), "[\"MEAL\"]");
			var failure = create(request).andExpect(status().isInternalServerError())
					.andExpect(jsonPath("$.error_code").value("INTERNAL_SERVER_ERROR"))
					.andExpect(jsonPath("$.message").value("서버 오류가 발생했습니다."))
					.andReturn().getResolvedException();
			assertThat(failure).isInstanceOf(DataIntegrityViolationException.class).hasRootCauseInstanceOf(SQLException.class);
			assertThat(countMeetings()).isZero();
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM meeting_purposes", Long.class)).isEqualTo(purposeRows);
		} finally {
			jdbc.execute("ALTER TABLE meeting_participants DROP CONSTRAINT ck_test_host");
		}
	}

	@Test
	void concurrentCreatesUseDistinctInviteCodesAndDatabaseEnforcesUniqueness() throws Exception {
		String body = body("null", "4", futureMeetingAt().toString(), "[\"ANY\"]");
		var start = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var first = executor.submit(() -> concurrentCreate(start, body));
			var second = executor.submit(() -> concurrentCreate(start, body));
			start.countDown();
			List<String> codes = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
			assertThat(codes).doesNotHaveDuplicates();

			assertThatThrownBy(() -> jdbc.update("""
					UPDATE meetings SET invite_code = ? WHERE host_user_id = ? AND invite_code = ?
					""", codes.getFirst(), hostId, codes.getLast())).isInstanceOf(DataIntegrityViolationException.class);
		}
		assertThat(countMeetings()).isEqualTo(2);
	}

	@Test
	void publishesMeetingCreationInOpenApi() throws Exception {
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['" + MEETINGS + "'].post.tags[0]").value("Meeting"))
				.andExpect(jsonPath("$.paths['" + MEETINGS + "'].post.responses['201']").exists())
				.andExpect(jsonPath("$.paths['" + MEETINGS + "'].post.responses['401']").exists())
				.andExpect(jsonPath("$.paths['" + MEETINGS + "'].post.responses['422']").exists())
				.andExpect(jsonPath("$.components.schemas.CreateMeetingRequest.required",
						containsInAnyOrder("capacity", "meeting_at", "purposes")))
				.andExpect(jsonPath("$.components.schemas.CreateMeetingRequest.properties.meeting_at.format").value("date-time"))
				.andExpect(jsonPath("$.components.schemas.CreateMeetingRequest.properties.capacity.type").value("integer"))
				.andExpect(jsonPath("$.components.schemas.CreateMeetingRequest.properties.purposes.items.enum",
						containsInAnyOrder("MEAL", "CAFE", "DRINK", "STUDY", "ACTIVITY", "ANY")))
				.andExpect(jsonPath("$.components.schemas.CreateMeetingResponse.properties.keys()",
						containsInAnyOrder("meeting_id", "name", "status", "invite_code", "invite_url")));
	}

	private static OffsetDateTime futureMeetingAt() {
		return LocalDate.now(SEOUL_OFFSET).plusDays(2).atTime(0, 30).atOffset(SEOUL_OFFSET);
	}

	private long countMeetings() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM meetings WHERE host_user_id = ?", Long.class, hostId);
	}

	private ResultActions create(String body) throws Exception {
		return mvc.perform(post(MEETINGS).session(session).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private String concurrentCreate(CountDownLatch start, String body) throws Exception {
		assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
		var response = create(body).andExpect(status().isCreated()).andReturn().getResponse();
		return json.readTree(response.getContentAsString()).get("invite_code").stringValue();
	}

	private static String body(String name, String capacity, String meetingAt, String purposes) {
		return """
				{"name":%s,"capacity":%s,"meeting_at":"%s","purposes":%s}
				""".formatted(name, capacity, meetingAt, purposes);
	}
}
