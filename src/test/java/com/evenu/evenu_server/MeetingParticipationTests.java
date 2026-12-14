package com.evenu.evenu_server;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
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
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MeetingParticipationTests {

	private static final String INVITATION = "/api/v1/invitations/{inviteCode}";
	private static final String GUEST = INVITATION + "/participants/guest";
	private static final String MEMBER = INVITATION + "/participants/user";
	private static final String MEETING = "/api/v1/meetings/{meetingId}";
	private static final String PARTICIPANTS = MEETING + "/participants";
	private static final String GUEST_COOKIE = "__Host-EVENU_GUEST";
	private static final String PASSWORD = "testPassword123";

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JsonMapper json;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void guestCookieIdentifiesTheParticipantAfterJoiningAndOnRetry() throws Exception {
		var meeting = createMeeting(3, "WAITING", 1);
		Cookie browser = visit(meeting);
		var created = guest(meeting, browser, "  친구1  ").andExpect(status().isCreated())
				.andExpect(jsonPath("$.meeting_id").value(meeting.id()))
				.andExpect(jsonPath("$.nickname").value("친구1"))
				.andExpect(jsonPath("$.guest_token_hash").doesNotExist())
				.andReturn().getResponse();
		long participantId = json.readTree(created.getContentAsString()).get("participant_id").longValue();
		assertThat(created.getCookie(GUEST_COOKIE).getValue()).isEqualTo(browser.getValue());
		String stored = jdbc.queryForObject("SELECT guest_token_hash FROM meeting_participants WHERE id = ?",
				String.class, participantId);
		assertThat(stored).hasSize(64).isNotEqualTo(browser.getValue());

		guest(meeting, browser, "다른 닉네임").andExpect(status().isCreated())
				.andExpect(jsonPath("$.participant_id").value(participantId))
				.andExpect(jsonPath("$.nickname").value("친구1"));
		mvc.perform(get(INVITATION, meeting.code()).cookie(browser)).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(true)).andExpect(jsonPath("$.can_join").value(false));
		mvc.perform(get(INVITATION, meeting.code())).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(false)).andExpect(jsonPath("$.can_join").value(true));
		assertThat(count(meeting)).isEqualTo(2);

		jdbc.update("UPDATE meeting_participants SET origin_status = 'COMPLETED' WHERE id = ?", meeting.hostParticipantId());
		jdbc.update("INSERT INTO participant_origins(participant_id,place_name,address,lat,lng) VALUES (?,'서울역','비공개 주소',37.5,127.1)",
				meeting.hostParticipantId());
		mvc.perform(get(MEETING, meeting.id()).cookie(browser)).andExpect(status().isOk())
				.andExpect(jsonPath("$.host_participant_id").value(meeting.hostParticipantId()))
				.andExpect(jsonPath("$.invite_code").value(meeting.code()))
				.andExpect(jsonPath("$.needs_recalculation").value(false))
				.andExpect(jsonPath("$.purposes[0]").value("MEAL"))
				.andExpect(jsonPath("$.participants[0].origin_place_name").value("서울역"))
				.andExpect(jsonPath("$.participants[1].origin_place_name").value(org.hamcrest.Matchers.nullValue()));
		jdbc.update("UPDATE meetings SET status='RESULT', capacity=2 WHERE id=?", meeting.id());
		mvc.perform(get(MEETING, meeting.id()).cookie(browser)).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("RESULT"))
				.andExpect(jsonPath("$.invite_code").value(meeting.code()));
		mvc.perform(get(PARTICIPANTS, meeting.id()).cookie(browser)).andExpect(status().isOk())
				.andExpect(jsonPath("$.capacity").value(2))
				.andExpect(jsonPath("$.participant_count").value(2))
				.andExpect(jsonPath("$.origin_completed_count").value(1))
				.andExpect(jsonPath("$.participants[0].label").value("A"))
				.andExpect(jsonPath("$.participants[0].is_host").value(true))
				.andExpect(jsonPath("$.participants[0].origin_status").value("COMPLETED"))
				.andExpect(jsonPath("$.participants[0].origin_place_name").value("서울역"))
				.andExpect(jsonPath("$.participants[0].address").doesNotExist())
				.andExpect(jsonPath("$.participants[1].origin_place_name").value(org.hamcrest.Matchers.nullValue()))
				.andExpect(jsonPath("$.participants[1].label").value("B"))
				.andExpect(jsonPath("$.participants[1].nickname").value("친구1"))
				.andExpect(jsonPath("$.participants[1].is_host").value(false))
				.andExpect(jsonPath("$.participants[1].origin_status").value("PENDING"))
				.andExpect(jsonPath("$.participants[1].keys()",
						containsInAnyOrder("participant_id", "label", "nickname", "is_host", "origin_status", "origin_place_name")));
	}

	@Test
	void memberJoinsWithLoginSessionAndRetriesWithoutAddingAnotherParticipant() throws Exception {
		var meeting = createMeeting(2, "WAITING", 1);
		var member = user("테스트 회원");
		var session = login(member);
		mvc.perform(post(MEMBER, meeting.code())).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error_code").value("UNAUTHORIZED"));
		var first = mvc.perform(post(MEMBER, meeting.code()).session(session)).andExpect(status().isCreated())
				.andExpect(jsonPath("$.nickname").value("테스트 회원"))
				.andExpect(jsonPath("$.default_origin_applied").value(false)).andReturn().getResponse();
		long participantId = json.readTree(first.getContentAsString()).get("participant_id").longValue();
		mvc.perform(post(MEMBER, meeting.code()).session(session)).andExpect(status().isCreated())
				.andExpect(jsonPath("$.participant_id").value(participantId));
		assertThat(jdbc.queryForObject("SELECT user_id FROM meeting_participants WHERE id = ?", Long.class, participantId))
				.isEqualTo(member.getId());
		mvc.perform(get(MEETING, meeting.id()).session(session)).andExpect(status().isOk());
		mvc.perform(get(INVITATION, meeting.code()).session(session)).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(true));
		assertThat(count(meeting)).isEqualTo(2);
	}

	@Test
	void guestNicknameValidationAndCollisionIncludeTheHost() throws Exception {
		var meeting = createMeeting(4, "WAITING", 1);
		Cookie browser = visit(meeting);
		guest(meeting, browser, "가").andExpect(status().is(422))
				.andExpect(jsonPath("$.error_code").value("INVALID_REQUEST"));
		guest(meeting, browser, "가".repeat(11)).andExpect(status().is(422));
		guest(meeting, browser, " HOST ").andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("DUPLICATE_NICKNAME"));
		guest(meeting, browser, "Guest").andExpect(status().isCreated());
		guest(meeting, visit(meeting), "guest").andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("DUPLICATE_NICKNAME"));
		assertThat(count(meeting)).isEqualTo(2);
	}

	@Test
	void simultaneousGuestAndMemberRequestsCannotBothClaimTheLastSpot() throws Exception {
		var meeting = createMeeting(2, "WAITING", 1);
		var browser = visit(meeting);
		var member = login(user("테스트 회원"));
		var start = new CountDownLatch(1);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var a = workers.submit(() -> {
				assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
				return guest(meeting, browser, "친구1");
			});
			var b = workers.submit(() -> {
				assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
				return mvc.perform(post(MEMBER, meeting.code()).session(member));
			});
			start.countDown();
			var results = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
			assertThat(results).extracting(r -> r.andReturn().getResponse().getStatus())
					.containsExactlyInAnyOrder(201, 409);
			for (var result : results) {
				if (result.andReturn().getResponse().getStatus() == 409) {
					result.andExpect(jsonPath("$.error_code").value("MEETING_FULL"));
				}
			}
		}
		assertThat(count(meeting)).isEqualTo(2);
	}

	@Test
	void simultaneousGuestRetriesWithTheSameCookieReturnTheSameParticipant() throws Exception {
		var meeting = createMeeting(3, "WAITING", 1);
		var browser = visit(meeting);
		var start = new CountDownLatch(1);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var a = workers.submit(() -> concurrentGuest(meeting, browser, start, "첫 요청"));
			var b = workers.submit(() -> concurrentGuest(meeting, browser, start, "다른 요청"));
			start.countDown();
			assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo(b.get(10, TimeUnit.SECONDS));
		}
		assertThat(count(meeting)).isEqualTo(2);
	}

	@ParameterizedTest
	@CsvSource({
		"CONFIRMED, 1, 409, MEETING_ALREADY_CONFIRMED",
		"WAITING, -1, 409, INVALID_MEETING_STATE",
		"PAST, -1, 409, INVALID_MEETING_STATE",
		"WAITING, -31, 410, MEETING_EXPIRED",
		"EXPIRED, 1, 410, MEETING_EXPIRED",
		"DELETED, 1, 404, MEETING_NOT_FOUND"
	})
	void closedMeetingsRejectNewParticipants(String state, int offsetDays, int httpStatus, String code)
			throws Exception {
		var meeting = createMeeting(4, state, offsetDays);
		guest(meeting, null, "친구1").andExpect(status().is(httpStatus)).andExpect(jsonPath("$.error_code").value(code));
		mvc.perform(post(MEMBER, meeting.code()).session(login(user("테스트 회원"))))
				.andExpect(status().is(httpStatus)).andExpect(jsonPath("$.error_code").value(code));
		assertThat(count(meeting)).isEqualTo(1);
	}

	@Test
	void onlyMatchingRoomMembershipGrantsAccessAndGuestAuthorityExpires() throws Exception {
		var meeting = createMeeting(4, "WAITING", 1);
		var other = createMeeting(4, "WAITING", 1);
		var guest = visit(meeting);
		guest(meeting, guest, "친구1").andExpect(status().isCreated());
		var outsider = login(user("외부인"));
		jdbc.update("UPDATE meeting_participants SET origin_status='COMPLETED' WHERE id=?", meeting.hostParticipantId());
		jdbc.update("INSERT INTO participant_origins(participant_id,place_name,address,lat,lng) VALUES (?,'비공개 장소','주소',37.5,127.1)",
				meeting.hostParticipantId());
		for (String endpoint : new String[] {MEETING, PARTICIPANTS}) {
			mvc.perform(get(endpoint, meeting.id())).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.error_code").value("FORBIDDEN"));
			mvc.perform(get(endpoint, meeting.id()).session(outsider)).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.participants").doesNotExist())
					.andExpect(jsonPath("$.invite_code").doesNotExist());
			mvc.perform(get(endpoint, other.id()).cookie(guest)).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.participants").doesNotExist())
					.andExpect(jsonPath("$.invite_code").doesNotExist());
		}
		jdbc.update("UPDATE meetings SET status = 'CONFIRMED' WHERE id = ?", meeting.id());
		guest(meeting, guest, "친구1").andExpect(status().isCreated());
		var expired = LocalDateTime.now(ZoneOffset.UTC).minusDays(31);
		jdbc.update("UPDATE meetings SET meeting_at = ? WHERE id = ?", expired, meeting.id());
		mvc.perform(get(INVITATION, meeting.code()).cookie(guest)).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(false))
				.andExpect(jsonPath("$.participants").isEmpty());
		mvc.perform(get(PARTICIPANTS, meeting.id()).cookie(guest)).andExpect(status().isGone());
	}

	@Test
	void publishesAllParticipationAndWaitingRoomOperations() throws Exception {
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['" + GUEST + "'].post.tags[0]").value("Invitation"))
				.andExpect(jsonPath("$.paths['" + MEMBER + "'].post.tags[0]").value("Invitation"))
				.andExpect(jsonPath("$.paths['" + MEETING + "'].get.tags[0]").value("Meeting"))
				.andExpect(jsonPath("$.paths['" + PARTICIPANTS + "'].get.tags[0]").value("Participant"));
	}

	private long concurrentGuest(Fixture meeting, Cookie browser, CountDownLatch start, String nickname) throws Exception {
		assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
		var response = guest(meeting, browser, nickname).andExpect(status().isCreated()).andReturn().getResponse();
		return json.readTree(response.getContentAsString()).get("participant_id").longValue();
	}

	private Cookie visit(Fixture meeting) throws Exception {
		var response = mvc.perform(get(INVITATION, meeting.code())).andExpect(status().isOk())
				.andExpect(header().string("Set-Cookie", containsString("Secure")))
				.andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
				.andExpect(header().string("Set-Cookie", containsString("SameSite=Lax")))
				.andReturn().getResponse();
		return response.getCookie(GUEST_COOKIE);
	}

	private ResultActions guest(Fixture meeting, Cookie browser, String nickname) throws Exception {
		var request = post(GUEST, meeting.code()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"nickname\":\"%s\"}".formatted(nickname));
		if (browser != null) {
			request.cookie(browser);
		}
		return mvc.perform(request);
	}

	private MockHttpSession login(User user) throws Exception {
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"%s","password":"%s"}
								""".formatted(user.getEmail(), PASSWORD)))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	private User user(String nickname) {
		return users.save(new User(nickname, UUID.randomUUID() + "@example.test", encoder.encode(PASSWORD), true, true, false));
	}

	private Fixture createMeeting(int capacity, String state, int days) {
		long hostId = user("Host").getId();
		String code = UUID.randomUUID().toString().replace("-", "");
		var meetingAt = LocalDateTime.now(ZoneOffset.UTC).plusDays(days);
		jdbc.update("""
				INSERT INTO meetings (host_user_id, name, capacity, meeting_at, status, invite_code)
				VALUES (?, '테스트 약속', ?, ?, ?, ?)
				""", hostId, capacity, meetingAt, state, code);
		long id = jdbc.queryForObject("SELECT id FROM meetings WHERE invite_code = ?", Long.class, code);
		jdbc.update("""
				INSERT INTO meeting_participants (meeting_id, user_id, label, nickname, origin_status)
				VALUES (?, ?, 'A', 'Host', 'PENDING')
				""", id, hostId);
		jdbc.update("INSERT INTO meeting_purposes (meeting_id, purpose) VALUES (?, 'MEAL')", id);
		long hostParticipant = jdbc.queryForObject("SELECT id FROM meeting_participants WHERE meeting_id = ?", Long.class, id);
		return new Fixture(id, code, hostParticipant);
	}

	private long count(Fixture fixture) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM meeting_participants WHERE meeting_id = ?", Long.class, fixture.id());
	}

	private record Fixture(long id, String code, long hostParticipantId) {
	}
}
