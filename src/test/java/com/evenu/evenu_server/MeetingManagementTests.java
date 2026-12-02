package com.evenu.evenu_server;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import jakarta.servlet.http.Cookie;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MeetingManagementTests {

	private static final String MEETING = "/api/v1/meetings/{meetingId}";
	private static final String PARTICIPANT = MEETING + "/participants/{participantId}";
	private static final String ORIGIN = MEETING + "/participants/me/origin";
	private static final String INVITATION = "/api/v1/invitations/{inviteCode}";
	private static final String PASSWORD = "testPassword123";
	private static final String GUEST_COOKIE = "__Host-EVENU_GUEST";
	private static final String LOCATION = """
			{"place_name":"장소","address":"주소","lat":37.5,"lng":127.1}
			""";

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JsonMapper json;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void managementRequiresTheAuthenticatedHost() throws Exception {
		var host = login("방장");
		var member = login("일반 회원");
		var room = create(host, 4);
		long joined = joinMember(room, member);
		mvc.perform(patch(MEETING, room.id()).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error_code").value("UNAUTHORIZED"));
		mvc.perform(delete(MEETING, room.id())).andExpect(status().isUnauthorized());
		mvc.perform(delete(PARTICIPANT, room.id(), joined)).andExpect(status().isUnauthorized());
		edit(room, member, "{\"name\":\"변경\"}").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error_code").value("FORBIDDEN"));
		mvc.perform(delete(MEETING, room.id()).session(member)).andExpect(status().isForbidden());
		mvc.perform(delete(PARTICIPANT, room.id(), joined).session(member)).andExpect(status().isForbidden());
		assertThat(participantCount(room)).isEqualTo(2);
	}

	@Test
	void patchChangesOnlyProvidedFieldsAndValidatesThem() throws Exception {
		var host = login("방장");
		var room = create(host, 4);
		edit(room, host, "{\"name\":\"새 이름\"}").andExpect(status().isNoContent())
				.andExpect(content().string(""));
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("새 이름"))
				.andExpect(jsonPath("$.capacity").value(4))
				.andExpect(jsonPath("$.purposes", containsInAnyOrder("MEAL", "CAFE")));
		assertThat(jdbc.queryForObject("SELECT meeting_at FROM meetings WHERE id = ?", LocalDateTime.class, room.id()))
				.isEqualTo(room.time().withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());
		for (String body : new String[] {"{\"purposes\":[\"ANY\",\"MEAL\"]}", "{\"capacity\":1}",
				"{\"meeting_at\":\"2000-01-01T19:00:00+09:00\"}", "{\"meeting_at\":null}", "{\"status\":\"RESULT\"}",
				"{\"name\":\"" + "가".repeat(21) + "\"}"}) {
			edit(room, host, body).andExpect(status().is(422)).andExpect(jsonPath("$.error_code").value("INVALID_REQUEST"));
		}
		edit(room, host, "{\"capacity\":2,\"purposes\":[\"ANY\"]}").andExpect(status().isNoContent());
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(jsonPath("$.capacity").value(2))
				.andExpect(jsonPath("$.purposes", contains("ANY")));
	}

	@Test
	void resultFlagsOnlyActualTimeOrPurposeChangesAndPreservesAnExistingFlag() throws Exception {
		var host = login("방장");
		var room = create(host, 4);
		setStatus(room, "RESULT");
		edit(room, host, """
				{"meeting_at":"%s","purposes":["CAFE","MEAL"],"name":"이름만 변경"}
				""".formatted(room.time().withOffsetSameInstant(ZoneOffset.UTC))).andExpect(status().isNoContent());
		expectRecalculation(room, host, false);
		edit(room, host, "{\"purposes\":[\"DRINK\"]}").andExpect(status().isNoContent());
		expectRecalculation(room, host, true);
		edit(room, host, "{\"capacity\":3}").andExpect(status().isNoContent());
		expectRecalculation(room, host, true);

		var another = create(host, 4);
		setStatus(another, "RESULT");
		edit(another, host, """
				{"meeting_at":"%s"}
				""".formatted(another.time().plusHours(1))).andExpect(status().isNoContent());
		expectRecalculation(another, host, true);
	}

	@Test
	void confirmedMeetingAllowsOnlyNameChangesAndCannotRemoveParticipants() throws Exception {
		var host = login("방장");
		var room = create(host, 4);
		long participant = joinMember(room, login("다른 회원"));
		setStatus(room, "CONFIRMED");
		edit(room, host, "{\"name\":\"확정 후 변경\"}").andExpect(status().isNoContent());
		edit(room, host, "{\"name\":\"실패할 이름\",\"capacity\":4}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("INVALID_MEETING_STATE"));
		mvc.perform(delete(PARTICIPANT, room.id(), participant).session(host)).andExpect(status().isConflict());
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(jsonPath("$.name").value("확정 후 변경"));
	}

	@ParameterizedTest
	@CsvSource({"CALCULATING, 409", "PAST, 409", "EXPIRED, 410", "DELETED, 404"})
	void otherStatesRejectEditsAndRemoval(String state, int expected) throws Exception {
		var host = login("방장");
		var room = create(host, 4);
		long participant = joinMember(room, login("다른 회원"));
		setStatus(room, state);
		edit(room, host, "{\"name\":\"실패할 이름\"}").andExpect(status().is(expected));
		mvc.perform(delete(PARTICIPANT, room.id(), participant).session(host)).andExpect(status().is(expected));
		assertThat(participantCount(room)).isEqualTo(2);
	}

	@Test
	void capacityReductionAndJoinSerializeOnTheMeetingRow() throws Exception {
		var host = login("방장");
		var room = create(host, 3);
		joinMember(room, login("두 번째"));
		var incoming = login("세 번째");
		var start = new CountDownLatch(1);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var shrinking = workers.submit(() -> {
				assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
				return edit(room, host, "{\"capacity\":2}");
			});
			var joining = workers.submit(() -> {
				assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
				return mvc.perform(post(INVITATION + "/participants/user", room.code()).session(incoming));
			});
			start.countDown();
			var change = shrinking.get(10, TimeUnit.SECONDS);
			var join = joining.get(10, TimeUnit.SECONDS);
			if (change.andReturn().getResponse().getStatus() == 204) {
				join.andExpect(status().isConflict()).andExpect(jsonPath("$.error_code").value("MEETING_FULL"));
				assertThat(participantCount(room)).isEqualTo(2);
			} else {
				change.andExpect(status().isConflict())
						.andExpect(jsonPath("$.error_code").value("CAPACITY_BELOW_PARTICIPANT_COUNT"));
				join.andExpect(status().isCreated());
				assertThat(participantCount(room)).isEqualTo(3);
			}
		}
		assertThat(jdbc.queryForObject("SELECT capacity FROM meetings WHERE id = ?", Integer.class, room.id()))
				.isEqualTo(participantCount(room));
	}

	@Test
	void removalIsRoomScopedAndPurgesTheGuestOriginAndNickname() throws Exception {
		var host = login("방장");
		var room = create(host, 3);
		var other = create(host, 4);
		var guest = joinGuest(room);
		long otherParticipant = joinGuest(other, guest.cookie());
		var pendingMember = login("입력 전 회원");
		long pending = joinMember(room, pendingMember);
		mvc.perform(put(ORIGIN, room.id()).cookie(guest.cookie()).contentType(MediaType.APPLICATION_JSON).content(LOCATION))
				.andExpect(status().isOk());
		long hostParticipant = jdbc.queryForObject("SELECT id FROM meeting_participants WHERE meeting_id = ? AND label = 'A'",
				Long.class, room.id());
		mvc.perform(delete(PARTICIPANT, room.id(), hostParticipant).session(host)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("CANNOT_REMOVE_HOST"));
		mvc.perform(delete(PARTICIPANT, room.id(), otherParticipant).session(host)).andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error_code").value("PARTICIPANT_NOT_FOUND"));
		mvc.perform(get(INVITATION, room.code())).andExpect(jsonPath("$.can_join").value(false));

		setStatus(room, "RESULT");
		mvc.perform(delete(PARTICIPANT, room.id(), pending).session(host)).andExpect(status().isNoContent());
		expectRecalculation(room, host, false);
		mvc.perform(delete(PARTICIPANT, room.id(), guest.id()).session(host)).andExpect(status().isNoContent());
		expectRecalculation(room, host, true);
		assertParticipantPurged(guest.id());

		for (String path : new String[] {MEETING, MEETING + "/participants", ORIGIN}) {
			mvc.perform(get(path, room.id()).cookie(guest.cookie())).andExpect(status().isForbidden());
			mvc.perform(get(path, room.id()).session(pendingMember)).andExpect(status().isForbidden());
		}
		mvc.perform(get(MEETING + "/participants", room.id()).session(host))
				.andExpect(jsonPath("$.participant_count").value(1)).andExpect(jsonPath("$.origin_completed_count").value(0));
		mvc.perform(get(INVITATION, room.code()).cookie(guest.cookie()))
				.andExpect(jsonPath("$.already_joined").value(false)).andExpect(jsonPath("$.can_join").value(true));
		mvc.perform(get(MEETING, other.id()).cookie(guest.cookie())).andExpect(status().isOk());
		assertThat(participantCount(other)).isEqualTo(2);
	}

	@Test
	void deletionPurgesSensitiveRoomDataAndRemovesAllEntryPoints() throws Exception {
		var host = login("방장");
		mvc.perform(post("/api/v1/members/me/origins").session(host).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"label":"HOME","place_name":"집","address":"주소","lat":37.5,"lng":127.1,"is_default":true}
						""")).andExpect(status().isCreated());
		var room = create(host, 4);
		var other = create(host, 4);
		var guest = joinGuest(room);
		mvc.perform(put(ORIGIN, room.id()).cookie(guest.cookie()).contentType(MediaType.APPLICATION_JSON).content(LOCATION))
				.andExpect(status().isOk());
		setStatus(room, "CONFIRMED");
		mvc.perform(delete(MEETING, room.id()).session(host)).andExpect(status().isNoContent())
				.andExpect(content().string(""));
		assertParticipantPurged(guest.id());
		assertThat(participantCount(room)).isZero();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM meeting_purposes WHERE meeting_id = ?", Long.class, room.id()))
				.isZero();
		mvc.perform(get(INVITATION, room.code())).andExpect(status().isNotFound());
		mvc.perform(post(INVITATION + "/participants/user", room.code()).session(host)).andExpect(status().isNotFound());
		mvc.perform(post(INVITATION + "/participants/guest", room.code()).cookie(guest.cookie())
				.contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"손님\"}")).andExpect(status().isNotFound());
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/members/me/meetings").session(host).param("type", "UPCOMING"))
				.andExpect(jsonPath("$.meetings.length()").value(1)).andExpect(jsonPath("$.meetings[0].meeting_id").value(other.id()));
		mvc.perform(get("/api/v1/members/me/origins").session(host))
				.andExpect(jsonPath("$.origins[0].place_name").value("집"));
		mvc.perform(get(ORIGIN, other.id()).session(host)).andExpect(jsonPath("$.place_name").value("집"));
	}

	@Test
	void openApiDescribesThePatchShapeAndNoContentResponses() throws Exception {
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['" + MEETING + "'].patch.responses['204'].content").doesNotExist())
				.andExpect(jsonPath("$.paths['" + MEETING + "'].patch.responses['204'].description").exists())
				.andExpect(jsonPath("$.paths['" + PARTICIPANT + "'].delete.tags[0]").value("Participant"))
				.andExpect(jsonPath("$.paths['" + MEETING + "'].delete.responses['204']").exists())
				.andExpect(jsonPath("$.components.schemas.MeetingPatch.properties.keys()",
						containsInAnyOrder("name", "capacity", "meeting_at", "purposes")));
	}

	private void assertParticipantPurged(long id) {
		for (String sql : new String[] {"SELECT COUNT(*) FROM meeting_participants WHERE id = ?",
				"SELECT COUNT(*) FROM participant_origins WHERE participant_id = ?"}) {
			assertThat(jdbc.queryForObject(sql, Long.class, id)).isZero();
		}
	}

	private void expectRecalculation(Room room, MockHttpSession host, boolean expected) throws Exception {
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(status().isOk())
				.andExpect(jsonPath("$.needs_recalculation").value(expected));
	}

	private ResultActions edit(Room room, MockHttpSession host, String body) throws Exception {
		return mvc.perform(patch(MEETING, room.id()).session(host).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private int participantCount(Room room) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM meeting_participants WHERE meeting_id = ?", Integer.class, room.id());
	}

	private void setStatus(Room room, String state) {
		jdbc.update("UPDATE meetings SET status = ? WHERE id = ?", state, room.id());
	}

	private Room create(MockHttpSession host, int capacity) throws Exception {
		OffsetDateTime time = OffsetDateTime.now().plusDays(1).truncatedTo(ChronoUnit.SECONDS);
		JsonNode result = body(mvc.perform(post("/api/v1/meetings").session(host).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"name":"약속","capacity":%d,"meeting_at":"%s","purposes":["MEAL","CAFE"]}
						""".formatted(capacity, time))).andExpect(status().isCreated()));
		return new Room(result.get("meeting_id").longValue(), result.get("invite_code").stringValue(), time);
	}

	private long joinMember(Room room, MockHttpSession member) throws Exception {
		return body(mvc.perform(post(INVITATION + "/participants/user", room.code()).session(member))
				.andExpect(status().isCreated())).get("participant_id").longValue();
	}

	private Guest joinGuest(Room room) throws Exception {
		var cookie = mvc.perform(get(INVITATION, room.code())).andExpect(status().isOk())
				.andReturn().getResponse().getCookie(GUEST_COOKIE);
		return new Guest(cookie, joinGuest(room, cookie));
	}

	private long joinGuest(Room room, Cookie cookie) throws Exception {
		return body(mvc.perform(post(INVITATION + "/participants/guest", room.code()).cookie(cookie)
				.contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"손님\"}"))
				.andExpect(status().isCreated())).get("participant_id").longValue();
	}

	private MockHttpSession login(String nickname) throws Exception {
		var user = users.save(new User(nickname, UUID.randomUUID() + "@example.test", encoder.encode(PASSWORD),
				true, true, false));
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"email":"%s","password":"%s"}
						""".formatted(user.getEmail(), PASSWORD)))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	private JsonNode body(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private record Room(long id, String code, OffsetDateTime time) {
	}

	private record Guest(Cookie cookie, long id) {
	}
}
