package com.evenu.evenu_server;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MeetingOriginApiTests {

	private static final String ORIGINS = "/api/v1/members/me/origins";
	private static final String MINE = "/api/v1/members/me/meetings";
	private static final String MEETING = "/api/v1/meetings/{meetingId}";
	private static final String OWN_ORIGIN = MEETING + "/participants/me/origin";
	private static final String INVITATION = "/api/v1/invitations/{inviteCode}";
	private static final String PASSWORD = "testPassword123";
	private static final String GUEST_COOKIE = "__Host-EVENU_GUEST";

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder encoder;
	@Autowired JsonMapper json;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void originCrudKeepsOneDefaultAndScopesTheListToTheOwner() throws Exception {
		var owner = login(user("소유 회원"));
		var other = login(user("다른 회원"));
		mvc.perform(get(ORIGINS)).andExpect(status().isUnauthorized());
		long home = addOrigin(owner, "HOME", "Home", true);
		long work = addOrigin(owner, "WORK", "Work", false);
		createOrigin(owner, "HOME", "Second home", false).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("DUPLICATE_ORIGIN_LABEL"));
		mvc.perform(put(ORIGINS + "/{id}", work).session(owner).contentType(MediaType.APPLICATION_JSON)
				.content(savedOrigin("WORK", "Edited", true))).andExpect(status().isNoContent());
		mvc.perform(get(ORIGINS).session(owner)).andExpect(status().isOk())
				.andExpect(jsonPath("$.origins[0].origin_id").value(home))
				.andExpect(jsonPath("$.origins[0].is_default").value(false))
				.andExpect(jsonPath("$.origins[1].is_default").value(true))
				.andExpect(jsonPath("$.origins[1].place_name").value("Edited"))
				.andExpect(jsonPath("$.origins[1].lat").value(37.5));
		mvc.perform(get(ORIGINS).session(other)).andExpect(jsonPath("$.origins").isEmpty());
		mvc.perform(put(ORIGINS + "/{id}", home).session(other).contentType(MediaType.APPLICATION_JSON)
				.content(savedOrigin("HOME", "Other", true))).andExpect(status().isNotFound());
		mvc.perform(delete(ORIGINS + "/{id}", home).session(other)).andExpect(status().isNotFound());
		mvc.perform(delete(ORIGINS + "/{id}", work).session(owner)).andExpect(status().isNoContent());
		mvc.perform(get(ORIGINS).session(owner)).andExpect(jsonPath("$.origins[0].is_default").value(false));
	}

	@Test
	void concurrentDefaultRegistrationsLeaveExactlyOneDefault() throws Exception {
		var member = user("동시 회원");
		var session = login(member);
		var latch = new CountDownLatch(1);
		try (var pool = Executors.newFixedThreadPool(2)) {
			var home = pool.submit(() -> registerConcurrently(latch, session, "HOME"));
			var work = pool.submit(() -> registerConcurrently(latch, session, "WORK"));
			latch.countDown();
			assertThat(home.get(10, TimeUnit.SECONDS)).isNotEqualTo(work.get(10, TimeUnit.SECONDS));
		}
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_origins WHERE user_id = ? AND default_marker = 1",
				Long.class, member.getId())).isEqualTo(1);
	}

	@Test
	void rejectsInvalidFields() throws Exception {
		var session = login(user("검증 회원"));
		for (String value : new String[] {
				savedOrigin("SCHOOL", "  ", true),
				savedOrigin("OTHER", "학교", false),
				savedOrigin("HOME", "장소", false).replace("37.5", "91"),
				savedOrigin("HOME", "장소", false).replace("127.1", "-181"),
				savedOrigin("HOME", "장소", false).replace("\"주소\"", "null")}) {
			mvc.perform(post(ORIGINS).session(session).contentType(MediaType.APPLICATION_JSON).content(value))
					.andExpect(status().is(422)).andExpect(jsonPath("$.error_code").value("INVALID_REQUEST"));
		}
	}

	@Test
	void defaultOriginsAreCopiedForHostAndMemberWithoutRetroactiveChanges() throws Exception {
		var host = login(user("테스트 방장"));
		var member = login(user("초대 회원"));
		var old = meeting(host, "이전 약속", 1);
		long hostOrigin = addOrigin(host, "HOME", "Host home", true);
		long memberOrigin = addOrigin(member, "SCHOOL", "Member school", true);
		var room = meeting(host, "새 약속", 1);
		mvc.perform(get(OWN_ORIGIN, old.id()).session(host)).andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error_code").value("ORIGIN_NOT_FOUND"));
		mvc.perform(get(OWN_ORIGIN, room.id()).session(host)).andExpect(status().isOk())
				.andExpect(jsonPath("$.place_name").value("Host home"));
		mvc.perform(post(INVITATION + "/participants/user", room.code()).session(member))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.default_origin_applied").value(true));
		mvc.perform(put(ORIGINS + "/{id}", memberOrigin).session(member).contentType(MediaType.APPLICATION_JSON)
				.content(savedOrigin("SCHOOL", "New school", true))).andExpect(status().isNoContent());
		mvc.perform(delete(ORIGINS + "/{id}", hostOrigin).session(host)).andExpect(status().isNoContent());
		mvc.perform(post(INVITATION + "/participants/user", room.code()).session(member))
				.andExpect(jsonPath("$.default_origin_applied").value(true));
		mvc.perform(get(OWN_ORIGIN, room.id()).session(member)).andExpect(jsonPath("$.place_name").value("Member school"));
		mvc.perform(get(OWN_ORIGIN, room.id()).session(host)).andExpect(jsonPath("$.place_name").value("Host home"));
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(jsonPath("$.origin_completed_count").value(2));
	}

	@Test
	void guestCanOnlyAccessOwnOriginAndResultChangesMarkTheRoom() throws Exception {
		var host = login(user("방장"));
		var room = meeting(host, "대상 방", 1);
		var other = meeting(host, "다른 방", 2);
		var browser = guestJoin(room);
		var outsider = login(user("외부 회원"));
		mvc.perform(get(OWN_ORIGIN, room.id()).cookie(browser)).andExpect(status().isNotFound());
		mvc.perform(get(OWN_ORIGIN, room.id()).session(outsider)).andExpect(status().isForbidden());
		mvc.perform(put(OWN_ORIGIN, other.id()).cookie(browser).contentType(MediaType.APPLICATION_JSON)
				.content(location("다른 방"))).andExpect(status().isForbidden());
		mvc.perform(put(OWN_ORIGIN, room.id()).cookie(browser).contentType(MediaType.APPLICATION_JSON)
				.content(location("첫 위치"))).andExpect(status().isOk())
				.andExpect(jsonPath("$.origin_status").value("COMPLETED"))
				.andExpect(jsonPath("$.needs_recalculation").value(false));
		mvc.perform(get(OWN_ORIGIN, room.id()).session(host)).andExpect(status().isNotFound());
		jdbc.update("UPDATE meetings SET status = 'RESULT' WHERE id = ?", room.id());
		mvc.perform(put(OWN_ORIGIN, room.id()).cookie(browser).contentType(MediaType.APPLICATION_JSON)
				.content(location("첫 위치"))).andExpect(jsonPath("$.needs_recalculation").value(false));
		mvc.perform(put(OWN_ORIGIN, room.id()).cookie(browser).contentType(MediaType.APPLICATION_JSON)
				.content(location("수정 위치"))).andExpect(jsonPath("$.needs_recalculation").value(true));
		mvc.perform(get(MEETING, room.id()).session(host)).andExpect(jsonPath("$.needs_recalculation").value(true));
		mvc.perform(get(OWN_ORIGIN, room.id()).cookie(browser)).andExpect(jsonPath("$.place_name").value("수정 위치"));
	}

	@ParameterizedTest
	@CsvSource({"CALCULATING, 1, 409", "CONFIRMED, 1, 409", "WAITING, -1, 409", "WAITING, -31, 410"})
	void closedStatesRejectParticipantOriginUpdates(String state, int offsetDays, int expected) throws Exception {
		var host = login(user("방장"));
		var room = meeting(host, "상태 검증", 1);
		setTimeAndState(room, state, offsetDays);
		mvc.perform(put(OWN_ORIGIN, room.id()).session(host).contentType(MediaType.APPLICATION_JSON)
				.content(location("위치"))).andExpect(status().is(expected));
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(*) FROM participant_origins o JOIN meeting_participants p ON p.id = o.participant_id
				WHERE p.meeting_id = ?
				""", Long.class, room.id())).isZero();
	}

	@Test
	void memberMeetingListFiltersAndSortsWithoutDuplicatesOrExpiredLinks() throws Exception {
		var owner = login(user("목록 회원"));
		var other = login(user("다른 회원"));
		var later = meeting(owner, "나중 약속", 4);
		var near = meeting(other, "가까운 약속", 2);
		mvc.perform(post(INVITATION + "/participants/user", near.code()).session(owner)).andExpect(status().isCreated());
		jdbc.update("UPDATE meetings SET status='RESULT', capacity=2 WHERE id=?", near.id());
		meeting(other, "다른 약속", 1);
		var old = meeting(owner, "지난 약속", 2);
		setTimeAndState(old, "CONFIRMED", -1);
		var archive = meeting(owner, "보관 약속", 2);
		setTimeAndState(archive, "CONFIRMED", -31);
		jdbc.update("UPDATE meetings SET confirmed_place_name = '확정 장소' WHERE id = ?", archive.id());
		var deleted = meeting(owner, "삭제 약속", 1);
		jdbc.update("UPDATE meetings SET status = 'DELETED' WHERE id = ?", deleted.id());

		mvc.perform(get(MINE).param("type", "UPCOMING")).andExpect(status().isUnauthorized());
		mvc.perform(get(MINE).session(owner).param("type", "unknown")).andExpect(status().is(422));
		mvc.perform(get(MINE).session(owner).param("type", "UPCOMING")).andExpect(status().isOk())
				.andExpect(jsonPath("$.meetings.length()").value(2))
				.andExpect(jsonPath("$.meetings[0].meeting_id").value(near.id()))
				.andExpect(jsonPath("$.meetings[0].status").value("RESULT"))
				.andExpect(jsonPath("$.meetings[0].invite_code").value(near.code()))
				.andExpect(jsonPath("$.meetings[0].participant_count").value(2))
				.andExpect(jsonPath("$.meetings[0].confirmed_place_name").value(nullValue()))
				.andExpect(jsonPath("$.meetings[1].meeting_id").value(later.id()))
				.andExpect(jsonPath("$.meetings[1].invite_code").value(later.code()));
		mvc.perform(get(MINE).session(owner).param("type", "PAST")).andExpect(status().isOk())
				.andExpect(jsonPath("$.meetings.length()").value(2))
				.andExpect(jsonPath("$.meetings[0].meeting_id").value(old.id()))
				.andExpect(jsonPath("$.meetings[0].status").value("PAST"))
				.andExpect(jsonPath("$.meetings[0].invite_code").doesNotExist())
				.andExpect(jsonPath("$.meetings[1].status").value("EXPIRED"))
				.andExpect(jsonPath("$.meetings[1].meeting_id").doesNotExist())
				.andExpect(jsonPath("$.meetings[1].invite_code").doesNotExist())
				.andExpect(jsonPath("$.meetings[1].participant_count").doesNotExist())
				.andExpect(jsonPath("$.meetings[1].confirmed_place_name").value("확정 장소"));
		mvc.perform(get(MEETING, archive.id()).session(owner)).andExpect(status().isGone());
	}

	@Test
	void openApiDocumentsNewOperations() throws Exception {
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['" + ORIGINS + "'].post.responses['201']").exists())
				.andExpect(jsonPath("$.paths['" + ORIGINS + "/{originId}'].put.responses['204']").exists())
				.andExpect(jsonPath("$.paths['" + OWN_ORIGIN + "'].put.tags[0]").value("Participant"))
				.andExpect(jsonPath("$.paths['" + MINE + "'].get.tags[0]").value("Meeting"))
				.andExpect(jsonPath("$.components.schemas.MeetingItem.properties.invite_code.type").value("string"))
				.andExpect(jsonPath("$.components.schemas.MeetingDetail.properties.invite_code.type").value("string"));
	}

	private long registerConcurrently(CountDownLatch latch, MockHttpSession session, String label) throws Exception {
		assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
		return addOrigin(session, label, label, true);
	}

	private long addOrigin(MockHttpSession session, String label, String name, boolean isDefault) throws Exception {
		return body(createOrigin(session, label, name, isDefault).andExpect(status().isCreated())).get("origin_id").longValue();
	}

	private ResultActions createOrigin(MockHttpSession session, String label, String name, boolean isDefault) throws Exception {
		return mvc.perform(post(ORIGINS).session(session).contentType(MediaType.APPLICATION_JSON)
				.content(savedOrigin(label, name, isDefault)));
	}

	private Fixture meeting(MockHttpSession host, String name, int offsetDays) throws Exception {
		var result = body(mvc.perform(post("/api/v1/meetings").session(host).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"name":"%s","capacity":4,"meeting_at":"%s","purposes":["MEAL"]}
						""".formatted(name, OffsetDateTime.now().plusDays(offsetDays)))).andExpect(status().isCreated()));
		return new Fixture(result.get("meeting_id").longValue(), result.get("invite_code").stringValue());
	}

	private void setTimeAndState(Fixture room, String state, int days) {
		jdbc.update("UPDATE meetings SET status = ?, meeting_at = ? WHERE id = ?", state,
				LocalDateTime.now(ZoneOffset.UTC).plusDays(days), room.id());
	}

	private Cookie guestJoin(Fixture room) throws Exception {
		Cookie browser = mvc.perform(get(INVITATION, room.code())).andExpect(status().isOk())
				.andReturn().getResponse().getCookie(GUEST_COOKIE);
		mvc.perform(post(INVITATION + "/participants/guest", room.code()).cookie(browser)
				.contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"테스트 손님\"}"))
				.andExpect(status().isCreated());
		return browser;
	}

	private MockHttpSession login(User member) throws Exception {
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);
		return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"email":"%s","password":"%s"}
						""".formatted(member.getEmail(), PASSWORD))).andExpect(status().isOk())
				.andReturn().getRequest().getSession(false);
	}

	private User user(String nickname) {
		return users.save(new User(nickname, UUID.randomUUID() + "@example.test", encoder.encode(PASSWORD), true, true, false));
	}

	private JsonNode body(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private static String savedOrigin(String label, String name, boolean isDefault) {
		return """
				{"label":"%s","place_name":"%s","address":"주소","lat":37.5,"lng":127.1,"is_default":%s}
				""".formatted(label, name, isDefault);
	}

	private static String location(String name) {
		return """
				{"place_name":"%s","address":"주소","lat":37.5,"lng":127.1}
				""".formatted(name);
	}

	private record Fixture(long id, String code) {
	}
}
