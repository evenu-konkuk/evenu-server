package com.evenu.evenu_server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.oauth2.core.AuthorizationGrantType.AUTHORIZATION_CODE;
import static org.springframework.security.oauth2.core.ClientAuthenticationMethod.CLIENT_SECRET_POST;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
		"evenu.kakao.enabled=true",
		"evenu.kakao.frontend-success-url=https://frontend.example.test/login/complete"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class KakaoLoginTests {

	private static final String AUTHORIZE = "/oauth2/authorization/kakao";
	private static final String CALLBACK = "/login/oauth2/code/kakao";
	private static final String ME = "/api/v1/auth/me";
	private static final String LOGOUT = "/api/v1/auth/logout";
	private static final String REDIRECT_URI = "https://backend.example.test" + CALLBACK;
	private static final long KAKAO_ID = 601234567890L;
	private static final String ACCESS_TOKEN = "stub-access-token";
	private static final String REFRESH_TOKEN = "stub-refresh-token";
	private static final String PROVIDER_EMAIL = "matching-email@example.test";
	private static final AtomicInteger TOKEN_REQUESTS = new AtomicInteger();
	private static final AtomicInteger USER_INFO_REQUESTS = new AtomicInteger();
	private static final AtomicReference<String> TOKEN_FORM = new AtomicReference<>();
	private static final AtomicReference<String> USER_INFO_AUTHORIZATION = new AtomicReference<>();

	private static HttpServer kakao;

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@MockitoBean StringRedisTemplate redis;
	@MockitoBean ClientRegistrationRepository registrations;

	@BeforeAll
	static void startProvider() throws IOException {
		kakao = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		kakao.createContext("/token", exchange -> {
			TOKEN_REQUESTS.incrementAndGet();
			String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			TOKEN_FORM.set(form);
			if (form.contains("code=bad-code")) {
				respond(exchange, 400, """
						{"error":"invalid_grant","error_description":"provider details"}
						""");
				return;
			}
			respond(exchange, 200, """
					{"access_token":"%s","refresh_token":"%s","token_type":"bearer","expires_in":3600}
					""".formatted(ACCESS_TOKEN, REFRESH_TOKEN));
		});
		kakao.createContext("/user-info", exchange -> {
			USER_INFO_REQUESTS.incrementAndGet();
			USER_INFO_AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
			respond(exchange, 200, """
					{"id":%s,"kakao_account":{"email":"%s","profile":{"nickname":"Provider nickname"}}}
					""".formatted(KAKAO_ID, PROVIDER_EMAIL));
		});
		kakao.start();
	}

	@AfterAll
	static void stopProvider() {
		kakao.stop(0);
	}

	@BeforeEach
	void configureProvider() {
		String base = "http://127.0.0.1:" + kakao.getAddress().getPort();
		when(registrations.findByRegistrationId("kakao")).thenReturn(ClientRegistration.withRegistrationId("kakao")
				.clientId("stub-client-id")
				.clientSecret("stub-client-secret")
				.clientAuthenticationMethod(CLIENT_SECRET_POST)
				.authorizationGrantType(AUTHORIZATION_CODE)
				.redirectUri(REDIRECT_URI)
				.authorizationUri(base + "/authorize")
				.tokenUri(base + "/token")
				.userInfoUri(base + "/user-info")
				.userNameAttributeName("id")
				.build());
	}

	@Test
	void existingKakaoUserGetsSessionAndCanLogOut() throws Exception {
		insertUser("Saved name", "mapped@example.test", KAKAO_ID);
		try {
			long userId = jdbc.queryForObject("SELECT id FROM users WHERE kakao_user_id = ?", Long.class, KAKAO_ID);
			Authorization authorization = startLogin();
			String priorSessionId = authorization.session().getId();
			var result = callback(authorization, authorization.state(), "valid-code")
					.andExpect(redirectedUrl("https://frontend.example.test/login/complete"))
					.andReturn();
			var session = (MockHttpSession) result.getRequest().getSession(false);
			assertThat(session.getId()).isNotEqualTo(priorSessionId);

			String form = URLDecoder.decode(TOKEN_FORM.get(), StandardCharsets.UTF_8);
			assertThat(form.split("&")).contains("grant_type=authorization_code", "code=valid-code",
					"redirect_uri=" + REDIRECT_URI, "client_id=stub-client-id", "client_secret=stub-client-secret");
			assertThat(USER_INFO_AUTHORIZATION.get()).isEqualTo("Bearer " + ACCESS_TOKEN);
			assertSessionContainsNoProviderTokens(session);

			mvc.perform(get(ME).session(session)).andExpect(status().isOk())
					.andExpect(jsonPath("$.authenticated").value(true))
					.andExpect(jsonPath("$.user.user_id").value(userId))
					.andExpect(jsonPath("$.user.nickname").value("Saved name"))
					.andExpect(jsonPath("$.user.email").value("mapped@example.test"))
					.andExpect(jsonPath("$.user.login_type").value("KAKAO"));

			mvc.perform(get("/api/v1/members/me").session(session)).andExpect(status().isOk())
					.andExpect(jsonPath("$.member_id").value(userId))
					.andExpect(jsonPath("$.login_type").value("KAKAO"));
			mvc.perform(patch("/api/v1/members/me/password").session(session)
					.contentType("application/json").content("{}"))
					.andExpect(status().isForbidden())
					.andExpect(jsonPath("$.error_code").value("PASSWORD_CHANGE_UNAVAILABLE"));
			mvc.perform(delete("/api/v1/members/me").session(session))
					.andExpect(status().isForbidden())
					.andExpect(jsonPath("$.error_code").value("ACCOUNT_REAUTHENTICATION_REQUIRED"));

			mvc.perform(post(LOGOUT).session(session)).andExpect(status().isNoContent());
			assertThat(session.isInvalid()).isTrue();
			assertAnonymous(null);
		} finally {
			jdbc.update("DELETE FROM users WHERE kakao_user_id = ?", KAKAO_ID);
		}
	}

	@Test
	void emailLoginStillUsesItsOwnPrincipalWithKakaoEnabled() throws Exception {
		String email = "email-with-kakao-enabled@example.test";
		try {
			mvc.perform(post("/api/v1/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
					{"nickname":"Email user","email":"%s","password":"password123",
					 "password_confirm":"password123","agreements":{"terms":true,"privacy":true,"location":false}}
					""".formatted(email))).andExpect(status().isCreated());
			when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600"))).thenReturn(0L);

			var result = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
							.content("""
									{"email":"%s","password":"password123"}
									""".formatted(email)))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.login_type").value("EMAIL"))
					.andReturn();
			mvc.perform(get(ME).session((MockHttpSession) result.getRequest().getSession(false)))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.user.email").value(email))
					.andExpect(jsonPath("$.user.login_type").value("EMAIL"));
		} finally {
			jdbc.update("DELETE FROM users WHERE email = ?", email);
		}
	}

	@Test
	void unknownKakaoIdRequiresConsentBeforeCreatingASeparateAccount() throws Exception {
		String signup = "/api/v1/auth/kakao/signup";
		insertUser("Email user", PROVIDER_EMAIL, null);
		try {
			long originalCount = jdbc.queryForObject("SELECT COUNT(*) FROM users", Long.class);
			Authorization authorization = startLogin();
			String priorId = authorization.session().getId();
			var callbackResult = callback(authorization, authorization.state(), "valid-code")
					.andExpect(redirectedUrl("https://frontend.example.test/login/complete?kakao_signup=required"))
					.andReturn();
			var pendingSession = (MockHttpSession) callbackResult.getRequest().getSession(false);
			assertThat(pendingSession.getId()).isNotEqualTo(priorId);
			assertAnonymous(pendingSession);
			assertSessionContainsNoProviderTokens(pendingSession);
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Long.class)).isEqualTo(originalCount);

			mvc.perform(get(signup)).andExpect(status().isUnauthorized());
			var profile = tools.jackson.databind.json.JsonMapper.builder().build().readTree(
					mvc.perform(get(signup).session(pendingSession)).andExpect(status().isOk())
							.andExpect(jsonPath("$.nickname").value("Provider n"))
							.andExpect(jsonPath("$.kakao_user_id").doesNotExist())
							.andReturn().getResponse().getContentAsString());
			var csrfHeader = profile.path("csrf_header").asString();
			var csrfToken = profile.path("csrf_token").asString();
			String agreed = """
					{"nickname":"My name","agreements":{"terms":true,"privacy":true,"location":false}}
					""";
			mvc.perform(post(signup).session(pendingSession).contentType("application/json").content(agreed))
					.andExpect(status().isForbidden());
			mvc.perform(post(signup).session(pendingSession).header(csrfHeader, csrfToken).contentType("application/json")
							.content("""
									{"agreements":{"terms":true,"privacy":false,"location":false}}
									"""))
					.andExpect(status().is(422));
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Long.class)).isEqualTo(originalCount);

			String pendingId = pendingSession.getId();
			var completed = mvc.perform(post(signup).session(pendingSession).with(request -> {
						request.setRequestedSessionId(pendingId);
						request.setRequestedSessionIdValid(true);
						return request;
					}).header(csrfHeader, csrfToken).contentType("application/json").content(agreed))
					.andExpect(status().isCreated())
					.andExpect(jsonPath("$.login_type").value("KAKAO"))
					.andExpect(jsonPath("$.onboarding_required").value(true))
					.andReturn();
			var loggedIn = (MockHttpSession) completed.getRequest().getSession(false);
			assertThat(loggedIn.getId()).isNotEqualTo(pendingId);
			mvc.perform(get(ME).session(loggedIn)).andExpect(status().isOk())
					.andExpect(jsonPath("$.authenticated").value(true))
					.andExpect(jsonPath("$.user.nickname").value("My name"))
					.andExpect(jsonPath("$.user.email").value(org.hamcrest.Matchers.nullValue()));
			mvc.perform(post(signup).session(loggedIn).header(csrfHeader, csrfToken)
							.contentType("application/json").content(agreed))
					.andExpect(status().isUnauthorized());
			assertThat(jdbc.queryForObject("SELECT kakao_user_id FROM users WHERE email = ?", Long.class, PROVIDER_EMAIL)).isNull();
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE kakao_user_id=?", Integer.class, KAKAO_ID)).isEqualTo(1);
		} finally {
			jdbc.update("DELETE FROM users WHERE email = ? OR kakao_user_id = ?", PROVIDER_EMAIL, KAKAO_ID);
		}
	}

	@Test
	void callback401ReportsCookieWithoutSession(CapturedOutput output) throws Exception {
		mvc.perform(get("https://evenu-web.vercel.app" + CALLBACK)
						.cookie(new jakarta.servlet.http.Cookie("SESSION", "private-cookie-fixture"))
						.param("state", "private-state-fixture").param("code", "private-code-fixture"))
				.andExpect(status().isUnauthorized()).andExpect(content().string(""))
				.andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());

		assertThat(output.getAll()).contains("kakao_oauth_callback_failure error=authorization_request_not_found"
						+ " scheme=https host=evenu-web.vercel.app session_cookie_present=true http_session_present=false")
				.doesNotContain("private-cookie-fixture", "private-state-fixture", "private-code-fixture");
	}

	@Test
	void invalidStateAndCancelledAuthorizationDoNotExchangeCode(CapturedOutput output) throws Exception {
		int before = TOKEN_REQUESTS.get();
		Authorization invalid = startLogin();
		callback(invalid, "wrong-state", "valid-code").andExpect(status().isUnauthorized());
		assertAnonymous(invalid.session());

		Authorization cancelled = startLogin();
		mvc.perform(get(CALLBACK).session(cancelled.session()).param("state", cancelled.state())
						.param("error", "access_denied").param("error_description", "provider details"))
				.andExpect(status().isUnauthorized())
				.andExpect(content().string(""));
		assertAnonymous(cancelled.session());
		assertThat(TOKEN_REQUESTS.get()).isEqualTo(before);
		var callbackLogs = output.getAll().lines().filter(line -> line.contains("kakao_oauth_callback_failure")).toList();
		assertThat(callbackLogs).anySatisfy(line -> assertThat(line)
				.endsWith("error=access_denied scheme=http host=localhost session_cookie_present=false http_session_present=true"));
		assertThat(String.join("\n", callbackLogs)).doesNotContain("provider details", "wrong-state", "valid-code", cancelled.state(), "session_id=");
	}

	@Test
	void failedTokenExchangeDoesNotFetchUserInfoOrExposeProviderDetails() throws Exception {
		int before = USER_INFO_REQUESTS.get();
		Authorization authorization = startLogin();
		callback(authorization, authorization.state(), "bad-code")
				.andExpect(status().isUnauthorized())
				.andExpect(content().string(""));
		assertThat(USER_INFO_REQUESTS.get()).isEqualTo(before);
		assertAnonymous(authorization.session());
	}

	private Authorization startLogin() throws Exception {
		var result = mvc.perform(get(AUTHORIZE)).andExpect(status().isFound()).andReturn();
		var uri = UriComponentsBuilder.fromUriString(result.getResponse().getRedirectedUrl()).build();
		assertThat(uri.getPath()).isEqualTo("/authorize");
		assertThat(uri.getQueryParams().getFirst("client_id")).isEqualTo("stub-client-id");
		assertThat(uri.getQueryParams().getFirst("response_type")).isEqualTo("code");
		assertThat(URLDecoder.decode(uri.getQueryParams().getFirst("redirect_uri"), StandardCharsets.UTF_8))
				.isEqualTo(REDIRECT_URI);
		String state = URLDecoder.decode(uri.getQueryParams().getFirst("state"), StandardCharsets.UTF_8);
		assertThat(state).isNotBlank();
		return new Authorization((MockHttpSession) result.getRequest().getSession(false), state);
	}

	private ResultActions callback(Authorization authorization, String state, String code) throws Exception {
		return mvc.perform(get(CALLBACK).session(authorization.session()).with(request -> {
			request.setRequestedSessionId(authorization.session().getId());
			request.setRequestedSessionIdValid(true);
			return request;
		}).param("state", state).param("code", code));
	}

	private void assertAnonymous(MockHttpSession session) throws Exception {
		var request = get(ME);
		if (session != null) {
			request.session(session);
		}
		mvc.perform(request).andExpect(status().isOk()).andExpect(content().json("""
				{"authenticated":false,"user":null}
				"""));
	}

	private void insertUser(String nickname, String email, Long kakaoId) {
		jdbc.update("""
				INSERT INTO users (nickname, email, password_hash, terms_agreed, privacy_agreed, location_agreed, kakao_user_id)
				VALUES (?, ?, 'fixture-hash', TRUE, TRUE, FALSE, ?)
				""", nickname, email, kakaoId);
	}

	private static void assertSessionContainsNoProviderTokens(MockHttpSession session) throws IOException {
		var bytes = new ByteArrayOutputStream();
		try (var stream = new ObjectOutputStream(bytes)) {
			for (String name : Collections.list(session.getAttributeNames())) {
				stream.writeObject(session.getAttribute(name));
			}
		}
		String serialized = bytes.toString(StandardCharsets.ISO_8859_1);
		assertThat(serialized.contains(ACCESS_TOKEN) || serialized.contains(REFRESH_TOKEN)).isFalse();
	}

	private static void respond(HttpExchange exchange, int status, String json) throws IOException {
		try (exchange) {
			byte[] body = json.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
		}
	}

	private record Authorization(MockHttpSession session, String state) {
	}
}
