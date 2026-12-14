package com.evenu.evenu_server;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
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
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InvitationApiTests {

	private static final String INVITATION = "/api/v1/invitations/{inviteCode}";
	private static final String PASSWORD = "testPassword123";

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void publicInvitationReturnsOnlyTheDocumentedFields() throws Exception {
		var host = createUser("테스트 방장");
		var fixture = createMeeting(host, "WAITING", LocalDateTime.of(2099, 1, 1, 15, 30, 15), 4);
		addParticipant(fixture, createUser("다른 참여자"), "B");
		jdbc.update("UPDATE meeting_participants SET origin_status='COMPLETED' WHERE meeting_id=? AND label='A'", fixture.id());
		jdbc.update("""
				INSERT INTO participant_origins(participant_id, place_name, address, lat, lng)
				SELECT id, '공개 금지 장소', '공개 금지 주소', 37.5, 127.1
				FROM meeting_participants WHERE meeting_id=? AND label='A'
				""", fixture.id());
		mvc.perform(get(INVITATION, fixture.code()))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(content().json("""
						{"meeting_id":%d,"meeting_name":"테스트 약속","host_nickname":"테스트 방장",
						 "meeting_at":"2099-01-02T00:30:15+09:00","purposes":["CAFE","MEAL"],
						 "participant_count":2,"capacity":4,"status":"WAITING","already_joined":false,"can_join":true,
						 "participants":[{"label":"A","nickname":"테스트 방장","origin_status":"COMPLETED"},
						 {"label":"B","nickname":"다른 참여자","origin_status":"PENDING"}]}
						""".formatted(fixture.id()), JsonCompareMode.STRICT));
	}

	@Test
	void unknownAndDeletedInvitationsReturnTheCommonNotFoundError() throws Exception {
		var host = createUser("방장");
		var deleted = createMeeting(host, "DELETED", future(), 4);
		var removed = createMeeting(host, "WAITING", future(), 4);
		jdbc.update("DELETE FROM meetings WHERE id = ?", removed.id());
		for (String code : new String[] {"unknown-code", deleted.code(), removed.code()}) {
			mvc.perform(get(INVITATION, code)).andExpect(status().isNotFound())
					.andExpect(content().json("""
							{"error_code":"MEETING_NOT_FOUND","message":"약속방을 찾을 수 없습니다."}
							""", JsonCompareMode.STRICT));
		}
	}

	@Test
	void fullAndOverCapacityMeetingsRemainVisibleAndCannotBeJoined() throws Exception {
		var fixture = createMeeting(createUser("방장"), "WAITING", future(), 2);
		addParticipant(fixture, createUser("두번째"), "B");
		mvc.perform(get(INVITATION, fixture.code())).andExpect(status().isOk())
				.andExpect(jsonPath("$.participant_count").value(2))
				.andExpect(jsonPath("$.can_join").value(false));

		addParticipant(fixture, createUser("세번째"), "C");
		mvc.perform(get(INVITATION, fixture.code())).andExpect(status().isOk())
				.andExpect(jsonPath("$.participant_count").value(3))
				.andExpect(jsonPath("$.can_join").value(false));
	}

	@ParameterizedTest
	@CsvSource({
		"WAITING, 1, WAITING, true",
		"CALCULATING, 1, CALCULATING, true",
		"RESULT, 1, RESULT, true",
		"CONFIRMED, 1, CONFIRMED, false",
		"PAST, -1, PAST, false",
		"EXPIRED, -31, EXPIRED, false",
		"WAITING, -1, PAST, false",
		"CONFIRMED, -31, EXPIRED, false",
		"EXPIRED, 1, EXPIRED, false"
	})
	void participationDependsOnStatusAndMeetingTime(String stored, int offsetDays, String effective, boolean canJoin)
			throws Exception {
		var fixture = createMeeting(createUser("방장"), stored, LocalDateTime.now(ZoneOffset.UTC).plusDays(offsetDays), 4);
		mvc.perform(get(INVITATION, fixture.code())).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value(effective))
				.andExpect(jsonPath("$.can_join").value(canJoin));
	}

	@Test
	void participationIsBasedOnMembershipOfTheAuthenticatedUserInThisMeeting() throws Exception {
		var host = createUser("방장");
		var guest = createUser("참여 회원");
		var other = createUser("다른 회원");
		var fixture = createMeeting(host, "WAITING", future(), 4);
		addParticipant(fixture, guest, "B");
		createMeeting(other, "WAITING", future(), 4);

		mvc.perform(get(INVITATION, fixture.code()).session(login(guest))).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(true))
				.andExpect(jsonPath("$.can_join").value(false));
		mvc.perform(get(INVITATION, fixture.code()).session(login(other))).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(false))
				.andExpect(jsonPath("$.can_join").value(true));
		mvc.perform(get(INVITATION, fixture.code()).param("user_id", guest.getId().toString())).andExpect(status().isOk())
				.andExpect(jsonPath("$.already_joined").value(false))
				.andExpect(jsonPath("$.can_join").value(true));
	}

	@Test
	void publishesInvitationInOpenApi() throws Exception {
		mvc.perform(get("http://evenu-proxy.test/v3/api-docs")
						.header("X-Forwarded-Proto", "https").header("X-Forwarded-Host", "evenu-proxy.test"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.servers[0].url").value("/"))
				.andExpect(jsonPath("$.paths['" + INVITATION + "'].get.tags[0]").value("Invitation"))
				.andExpect(jsonPath("$.paths['" + INVITATION + "'].get.responses['200']").exists())
				.andExpect(jsonPath("$.paths['" + INVITATION + "'].get.responses['404']").exists())
				.andExpect(jsonPath("$.components.schemas.InvitationDetail.properties.meeting_at.format").value("date-time"));
	}

	private User createUser(String nickname) {
		return users.save(new User(nickname, UUID.randomUUID() + "@example.test", encoder.encode(PASSWORD), true, true, false));
	}

	private Fixture createMeeting(User host, String status, LocalDateTime atUtc, int capacity) {
		String code = UUID.randomUUID().toString().replace("-", "");
		jdbc.update("""
				INSERT INTO meetings (host_user_id, name, capacity, meeting_at, status, invite_code)
				VALUES (?, '테스트 약속', ?, ?, ?, ?)
				""", host.getId(), capacity, atUtc, status, code);
		long id = jdbc.queryForObject("SELECT id FROM meetings WHERE invite_code = ?", Long.class, code);
		var fixture = new Fixture(id, code);
		addParticipant(fixture, host, "A");
		jdbc.update("INSERT INTO meeting_purposes (meeting_id, purpose) VALUES (?, 'MEAL'), (?, 'CAFE')", id, id);
		return fixture;
	}

	private void addParticipant(Fixture fixture, User user, String label) {
		jdbc.update("""
				INSERT INTO meeting_participants (meeting_id, user_id, label, nickname, origin_status)
				VALUES (?, ?, ?, ?, 'PENDING')
				""", fixture.id(), user.getId(), label, user.getNickname());
	}

	private MockHttpSession login(User user) throws Exception {
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"%s","password":"%s"}
								""".formatted(user.getEmail(), PASSWORD)))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	private static LocalDateTime future() {
		return LocalDateTime.now(ZoneOffset.UTC).plusDays(1);
	}

	private record Fixture(long id, String code) {
	}
}
