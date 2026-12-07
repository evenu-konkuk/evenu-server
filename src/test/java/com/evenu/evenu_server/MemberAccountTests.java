package com.evenu.evenu_server;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import org.junit.jupiter.api.Test;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MemberAccountTests {
	private static final String ME = "/api/v1/members/me";
	private static final String AUTH_ME = "/api/v1/auth/me";
	private static final String PASSWORD = "oldPassword123";
	private static final String NEW_PASSWORD = "newPassword456";
	private static final String PROOF = "{\"current_password\":\"" + PASSWORD + "\"}";

	@Autowired MockMvc mvc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JdbcTemplate jdbc;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void profileBelongsToSessionAndNicknameDoesNotRewriteRoomSnapshots() throws Exception {
		mvc.perform(get(ME)).andExpect(status().isUnauthorized());
		mvc.perform(patch(ME).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
		mvc.perform(delete(ME)).andExpect(status().isUnauthorized());
		var member = user("이전 이름");
		var other = user("다른 회원");
		var session = login(member, PASSWORD);
		var room = room(member, 1, "WAITING");
		mvc.perform(get(ME).session(session).param("member_id", other.getId().toString())).andExpect(status().isOk())
				.andExpect(jsonPath("$.member_id").value(member.getId()))
				.andExpect(jsonPath("$.email").value(member.getEmail()))
				.andExpect(jsonPath("$.login_type").value("EMAIL"));
		for (String invalid : new String[] {"{\"nickname\":\"한\"}", "{\"nickname\":\"새 이름\",\"email\":\"x@example.test\"}",
				"{\"nickname\":123}", "{\"nickname\":\"" + "가".repeat(11) + "\"}"}) {
			mvc.perform(patch(ME).session(session).contentType(MediaType.APPLICATION_JSON).content(invalid))
					.andExpect(status().is(422));
		}
		mvc.perform(patch(ME).session(session).contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"  새 이름  \"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.nickname").value("새 이름"));
		mvc.perform(get(AUTH_ME).session(session)).andExpect(jsonPath("$.user.nickname").value("새 이름"));
		mvc.perform(get("/api/v1/invitations/{code}", room.code())).andExpect(jsonPath("$.host_nickname").value("이전 이름"));
		mvc.perform(get("/api/v1/meetings/{id}", room.id()).session(session))
				.andExpect(jsonPath("$.participants[0].nickname").value("이전 이름"));
		assertThat(users.findById(other.getId()).orElseThrow().getNickname()).isEqualTo("다른 회원");
	}

	@Test
	void passwordErrorsAreDistinctAndChangingItRevokesBothSessions() throws Exception {
		var member = user("테스트");
		var current = login(member, PASSWORD);
		var parallel = login(member, PASSWORD);
		mvc.perform(patch(ME + "/password").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isUnauthorized());
		change(current, "wrongPassword123", NEW_PASSWORD, NEW_PASSWORD, 401, "CURRENT_PASSWORD_INCORRECT");
		change(current, PASSWORD, "short1", "short1", 422, "INVALID_NEW_PASSWORD");
		change(current, PASSWORD, NEW_PASSWORD, "different123", 422, "PASSWORD_CONFIRM_MISMATCH");
		change(current, PASSWORD, NEW_PASSWORD, NEW_PASSWORD, 204, null);
		assertThat(current.isInvalid()).isTrue();
		mvc.perform(get(AUTH_ME).session(parallel)).andExpect(jsonPath("$.authenticated").value(false));
		assertThat(parallel.isInvalid()).isTrue();
		var hash = users.findById(member.getId()).orElseThrow().getPasswordHash();
		assertThat(encoder.matches(NEW_PASSWORD, hash)).isTrue();
		assertThat(hash).isNotEqualTo(NEW_PASSWORD);
		mvc.perform(get(ME).session(login(member, NEW_PASSWORD))).andExpect(status().isOk());
	}

	@Test
	void withdrawalErasesOwnedUpcomingDataAndAnonymizesHistoryWithoutDeletingOtherResults() throws Exception {
		var member = user("탈퇴 회원");
		var other = user("다른 방장");
		var current = login(member, PASSWORD);
		var parallel = login(member, PASSWORD);
		var outsider = login(other, PASSWORD);
		var upcoming = room(member, 2, "CONFIRMED");
		var past = room(member, -1, "CONFIRMED");
		var different = room(other, 2, "CONFIRMED");
		long guestId = guest(upcoming);
		long pastGuest = guest(past);
		long departed = participant(different, member, "B");
		long preserved = jdbc.queryForObject("SELECT id FROM meeting_participants WHERE meeting_id=? AND label='A'",
				Long.class, different.id());
		origin(guestId);
		origin(pastGuest);
		origin(departed);
		origin(preserved);
		savedOrigin(member);
		attachResult(upcoming, guestId, guestId);
		attachResult(past, pastGuest, pastGuest);
		attachResult(different, departed, preserved);

		mvc.perform(delete(ME).session(current).contentType(MediaType.APPLICATION_JSON).content("{\"current_password\":\"wrong\"}"))
				.andExpect(status().isUnauthorized());
		mvc.perform(delete(ME).session(current).contentType(MediaType.APPLICATION_JSON).content(PROOF))
				.andExpect(status().isNoContent()).andExpect(content().string(""));
		assertThat(current.isInvalid()).isTrue();
		mvc.perform(get(AUTH_ME).session(parallel)).andExpect(jsonPath("$.authenticated").value(false));
		mvc.perform(get(ME)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/meetings/{id}", different.id())).andExpect(status().isForbidden());
		assertThat(users.findById(member.getId())).isEmpty();
		assertThat(count("SELECT COUNT(*) FROM member_origins WHERE user_id=?", member.getId())).isZero();
		assertThat(count("SELECT COUNT(*) FROM meetings WHERE id=?", upcoming.id())).isZero();
		mvc.perform(get("/api/v1/invitations/{code}", upcoming.code())).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/public/results/{code}", shareCode(upcoming))).andExpect(status().isNotFound());
		assertThat(count("SELECT COUNT(*) FROM meetings WHERE id=? AND host_user_id IS NULL", past.id())).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM meeting_participants WHERE id=?", pastGuest)).isZero();
		assertThat(count("SELECT COUNT(*) FROM participant_origins WHERE participant_id=?", departed)).isZero();
		assertThat(count("SELECT COUNT(*) FROM participant_origins WHERE participant_id=?", preserved)).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM meeting_confirmations WHERE meeting_id=?", different.id())).isEqualTo(1);
		mvc.perform(get("/api/v1/meetings/{id}", different.id()).session(outsider))
				.andExpect(jsonPath("$.participants[1].nickname").value("탈퇴한 사용자"));
		mvc.perform(get("/api/v1/meetings/{id}/recommendations", different.id()).session(outsider))
				.andExpect(jsonPath("$.recommendations[0].participant_times.length()").value(1))
				.andExpect(jsonPath("$.recommendations[0].participant_times[0].participant_id").value(preserved));
	}

	@Test
	void failedAccountDeletionRollsBackRoomAndAccountChanges() throws Exception {
		var member = user("롤백 회원");
		var session = login(member, PASSWORD);
		var room = room(member, 1, "WAITING");
		long guest = guest(room);
		origin(guest);
		savedOrigin(member);
		jdbc.execute("CREATE TABLE account_delete_guard (user_id BIGINT NOT NULL REFERENCES users(id))");
		try {
			jdbc.update("INSERT INTO account_delete_guard VALUES (?)", member.getId());
			mvc.perform(delete(ME).session(session).contentType(MediaType.APPLICATION_JSON).content(PROOF))
					.andExpect(status().isInternalServerError());
			assertThat(session.isInvalid()).isFalse();
			mvc.perform(get(ME).session(session)).andExpect(status().isOk());
			assertThat(count("SELECT COUNT(*) FROM meetings WHERE id=?", room.id())).isEqualTo(1);
			assertThat(count("SELECT COUNT(*) FROM participant_origins WHERE participant_id=?", guest)).isEqualTo(1);
			assertThat(count("SELECT COUNT(*) FROM member_origins WHERE user_id=?", member.getId())).isEqualTo(1);
		} finally {
			jdbc.execute("DROP TABLE account_delete_guard");
		}
	}

	private void change(MockHttpSession session, String current, String password, String confirm, int statusCode, String code)
			throws Exception {
		var result = mvc.perform(patch(ME + "/password").session(session).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"current_password":"%s","new_password":"%s","new_password_confirm":"%s"}
						""".formatted(current, password, confirm))).andExpect(status().is(statusCode));
		if (code == null) result.andExpect(content().string(""));
		else result.andExpect(jsonPath("$.error_code").value(code));
	}

	private User user(String nickname) {
		return users.save(new User(nickname, UUID.randomUUID() + "@example.test", encoder.encode(PASSWORD), true, true, false));
	}

	private MockHttpSession login(User member, String password) throws Exception {
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(member.getEmail(), password)))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	private Room room(User host, int days, String status) {
		String code = UUID.randomUUID().toString().replace("-", "");
		jdbc.update("""
				INSERT INTO meetings(host_user_id,name,capacity,meeting_at,status,invite_code,confirmed_place_name)
				VALUES (?,'약속',4,?,?,?,'역')
				""", host.getId(), LocalDateTime.now(ZoneOffset.UTC).plusDays(days), status, code);
		var room = new Room(jdbc.queryForObject("SELECT id FROM meetings WHERE invite_code=?", Long.class, code), code);
		participant(room, host, "A");
		return room;
	}

	private long guest(Room room) {
		jdbc.update("""
				INSERT INTO meeting_participants(meeting_id,guest_token_hash,label,nickname,origin_status)
				VALUES (?,?,'B','비회원','COMPLETED')
				""", room.id(), "a".repeat(64));
		return jdbc.queryForObject("SELECT id FROM meeting_participants WHERE meeting_id=? AND label='B'", Long.class, room.id());
	}

	private long participant(Room room, User user, String label) {
		jdbc.update("""
				INSERT INTO meeting_participants(meeting_id,user_id,label,nickname,origin_status)
				VALUES (?,?,?,?,'COMPLETED')
				""", room.id(), user.getId(), label, user.getNickname());
		return jdbc.queryForObject("SELECT id FROM meeting_participants WHERE meeting_id=? AND label=?", Long.class, room.id(), label);
	}

	private void origin(long participant) {
		jdbc.update("INSERT INTO participant_origins VALUES (?,'장소','주소',37.5,127.1)", participant);
	}

	private void savedOrigin(User user) {
		jdbc.update("""
				INSERT INTO member_origins(user_id,label,place_name,address,lat,lng,default_marker)
				VALUES (?,'HOME','장소','주소',37.5,127.1,1)
				""", user.getId());
	}

	private void attachResult(Room room, long departed, long preserved) {
		jdbc.update("""
				INSERT INTO meeting_calculations(calculation_id,meeting_id,status,stage,result,deadline_at)
				VALUES (?,?,'COMPLETED','COMPLETED',?,?)
				""", UUID.randomUUID().toString(), room.id(), """
				{"recommendations":[{"participant_times":[{"participant_id":%d},{"participant_id":%d}]}]}
				""".formatted(departed, preserved), LocalDateTime.now(ZoneOffset.UTC));
		jdbc.update("""
				INSERT INTO meeting_confirmations(meeting_id,share_code,candidate_id,candidate_rank,valid,training_data,public_candidates)
				VALUES (?,?,'hub',1,TRUE,'{}','[]')
				""", room.id(), shareCode(room));
	}

	private static String shareCode(Room room) {
		return room.code().repeat(2);
	}

	private long count(String sql, long id) {
		return jdbc.queryForObject(sql, Long.class, id);
	}

	private record Room(long id, String code) {}
}
