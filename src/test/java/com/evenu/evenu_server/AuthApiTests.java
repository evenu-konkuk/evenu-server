package com.evenu.evenu_server;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
		"evenu.password-reset.frontend-url=https://frontend.example.test/recover?source=email",
		"evenu.password-reset.from=reset@example.test"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthApiTests {

	private static final String AVAILABILITY = "/api/v1/auth/email-availability";
	private static final String SIGNUP = "/api/v1/auth/signup";
	private static final String LOGIN = "/api/v1/auth/login";
	private static final String ME = "/api/v1/auth/me";
	private static final String LOGOUT = "/api/v1/auth/logout";
	private static final String RESET_REQUEST = "/api/v1/auth/password-reset/request";
	private static final String RESET_CONFIRM = "/api/v1/auth/password-reset/confirm";
	private static final String NEW_PASSWORD = "updatedPassword456";
	private static final String PASSWORD = "password123";
	private static final String AGREEMENTS = """
			{"terms":true,"privacy":true,"location":false}
			""";

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired PasswordEncoder passwordEncoder;
	@MockitoBean JavaMailSender mailSender;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void loginNormalizesEmailAndPersistsSecurityContextUntilLogout() throws Exception {
		String email = "session@example.com";
		signup(payload("효진", email, PASSWORD, PASSWORD, AGREEMENTS)).andExpect(status().isCreated());
		var existingSession = new MockHttpSession();
		String previousId = existingSession.getId();
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600")))
				.thenReturn(0L);

		var response = mvc.perform(post(LOGIN).session(existingSession).with(request -> {
					request.setRequestedSessionId(previousId);
					request.setRequestedSessionIdValid(true);
					return request;
				}).contentType(MediaType.APPLICATION_JSON)
						.content(loginPayload("  SESSION@Example.COM ", PASSWORD)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.user_id").isNumber())
				.andExpect(jsonPath("$.nickname").value("효진"))
				.andExpect(jsonPath("$.login_type").value("EMAIL"))
				.andExpect(jsonPath("$.onboarding_required").value(false))
				.andReturn();
		var session = (MockHttpSession) response.getRequest().getSession(false);
		assertThat(session.getId()).isNotEqualTo(previousId);
		mvc.perform(get(ME).session(session)).andExpect(status().isOk())
				.andExpect(jsonPath("$.authenticated").value(true))
				.andExpect(jsonPath("$.user.user_id").isNumber())
				.andExpect(jsonPath("$.user.nickname").value("효진"))
				.andExpect(jsonPath("$.user.email").value(email))
				.andExpect(jsonPath("$.user.login_type").value("EMAIL"));

		mvc.perform(post(LOGOUT).session(session)).andExpect(status().isNoContent())
				.andExpect(content().string(""));
		assertThat(session.isInvalid()).isTrue();
		mvc.perform(get(ME)).andExpect(status().isOk())
				.andExpect(content().json("""
						{"authenticated":false,"user":null}
						"""));
	}

	@Test
	void unknownEmailAndWrongPasswordHaveSameResponseAndNoSession() throws Exception {
		String email = "login-errors@example.com";
		signup(payload("효진", email, PASSWORD, PASSWORD, AGREEMENTS)).andExpect(status().isCreated());
		when(redis.execute(any(), anyList(), eq("false"), eq("5"), eq("600")))
				.thenReturn(0L);

		String expected = login(email, "wrongPassword123").andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error_code").value("INVALID_CREDENTIALS"))
				.andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull())
				.andReturn().getResponse().getContentAsString();
		login("unknown-login@example.com", "wrongPassword123").andExpect(status().isUnauthorized())
				.andExpect(content().string(expected))
				.andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());
	}

	@Test
	void lockedLoginRejectsCorrectPasswordUntilRedisAllowsIt() throws Exception {
		String email = "locked@example.com";
		signup(payload("효진", email, PASSWORD, PASSWORD, AGREEMENTS)).andExpect(status().isCreated());
		when(redis.execute(any(), anyList(), eq("false"), eq("5"), eq("600")))
				.thenReturn(0L, 0L, 0L, 0L, 1L);
		when(redis.execute(any(), anyList(), eq("true"), eq("5"), eq("600")))
				.thenReturn(1L, 0L);

		for (int attempt = 0; attempt < 4; attempt++) {
			login(email, "wrongPassword123").andExpect(status().isUnauthorized());
		}
		login(email, "wrongPassword123").andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.error_code").value("ACCOUNT_LOCKED"));
		login(email, PASSWORD).andExpect(status().isTooManyRequests())
				.andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());
		login(email, PASSWORD).andExpect(status().isOk());
	}

	@Test
	void unknownEmailReceivesGenericResponseWithoutMail() throws Exception {
		requestReset("absent@example.com")
				.andExpect(status().isOk())
				.andExpect(content().json("""
						{"message":"입력한 이메일이 가입되어 있다면 비밀번호 재설정 메일을 전송합니다."}
						"""));
		verify(mailSender, never()).send(any(SimpleMailMessage.class));
	}

	@Test
	void resetEmailsConfiguredLinkAndStoresOnlyHash() throws Exception {
		String email = "reset@example.com";
		signup(payload("효진", email, PASSWORD, PASSWORD, AGREEMENTS)).andExpect(status().isCreated());

		String unknownResponse = requestReset("absent@example.com").andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		String knownResponse = requestReset("RESET@example.com").andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		assertThat(knownResponse).isEqualTo(unknownResponse);
		String token = mailedToken(email);
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(*) FROM password_reset_tokens t JOIN users u ON t.user_id = u.id
				WHERE u.email = ? AND t.token_hash = ? AND t.used_at IS NULL
				""", Long.class, email, tokenHash(token))).isEqualTo(1);

		confirmReset(token, "short", "short").andExpect(status().is(422));
		confirmReset(token, NEW_PASSWORD, PASSWORD).andExpect(status().is(422));
		confirmReset(token, NEW_PASSWORD, NEW_PASSWORD)
				.andExpect(status().isNoContent())
				.andExpect(content().string(""));
		assertPassword(email, NEW_PASSWORD);
		confirmReset(token, PASSWORD, PASSWORD).andExpect(status().is(422));
		assertPassword(email, NEW_PASSWORD);
	}

	@Test
	void expiredTokenCannotChangePassword() throws Exception {
		String email = "expired@example.com";
		String token = issueResetToken(email);
		jdbc.update("UPDATE password_reset_tokens SET expires_at = ? WHERE token_hash = ?",
				Timestamp.from(Instant.now().minusSeconds(60)), tokenHash(token));

		confirmReset(token, NEW_PASSWORD, NEW_PASSWORD).andExpect(status().is(422));
		assertPassword(email, PASSWORD);
	}

	@Test
	void concurrentConfirmationsConsumeTokenOnlyOnce() throws Exception {
		String email = "concurrent-reset@example.com";
		String token = issueResetToken(email);
		CountDownLatch start = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var first = executor.submit(() -> concurrentConfirm(start, token, NEW_PASSWORD));
			var second = executor.submit(() -> concurrentConfirm(start, token, "otherPassword789"));
			start.countDown();
			int firstStatus = first.get(15, TimeUnit.SECONDS);
			int secondStatus = second.get(15, TimeUnit.SECONDS);
			assertThat(new int[] {firstStatus, secondStatus}).containsExactlyInAnyOrder(204, 422);
			assertPassword(email, firstStatus == 204 ? NEW_PASSWORD : "otherPassword789");
		}
	}

	@Test
	void swaggerPublishesAuthContract() throws Exception {
		mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/swagger-ui/index.html"));
		mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
		mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk())
				.andExpect(jsonPath("$.url").value("/v3/api-docs"));
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['" + LOGIN + "'].post.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.paths['" + LOGIN + "'].post.responses['401']").exists())
				.andExpect(jsonPath("$.paths['" + LOGIN + "'].post.responses['429']").exists())
				.andExpect(jsonPath("$.paths['" + LOGIN + "'].post.responses['200'].content.*.schema.$ref")
						.value(contains("#/components/schemas/LoginResponse")))
				.andExpect(jsonPath("$.components.schemas.LoginRequest.required", containsInAnyOrder("email", "password")))
				.andExpect(jsonPath("$.components.schemas.LoginResponse.properties.keys()",
						containsInAnyOrder("user_id", "nickname", "login_type", "onboarding_required")))
				.andExpect(jsonPath("$.paths['" + ME + "'].get.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.components.schemas.CurrentUserResponse.properties.keys()",
						containsInAnyOrder("authenticated", "user")))
				.andExpect(jsonPath("$.components.schemas.CurrentUserResponse.properties.user.$ref")
						.value("#/components/schemas/NullableCurrentUser"))
				.andExpect(jsonPath("$.components.schemas.NullableCurrentUser.oneOf[*].$ref",
						containsInAnyOrder("#/components/schemas/CurrentUser", "#/components/schemas/NullUser")))
				.andExpect(jsonPath("$.components.schemas.NullUser.type").value("null"))
				.andExpect(jsonPath("$.components.schemas.CurrentUser.properties.keys()",
						containsInAnyOrder("user_id", "nickname", "email", "login_type")))
				.andExpect(jsonPath("$.paths['" + LOGOUT + "'].post.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.paths['" + LOGOUT + "'].post.responses['204'].description").isNotEmpty())
				.andExpect(jsonPath("$.paths['" + LOGOUT + "'].post.responses['204'].content").doesNotExist())
				.andExpect(jsonPath("$.paths['" + AVAILABILITY + "'].get.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.paths['" + AVAILABILITY + "'].get.parameters[0].name").value("email"))
				.andExpect(jsonPath("$.paths['" + AVAILABILITY + "'].get.parameters[0].required").value(true))
				.andExpect(jsonPath("$.paths['" + SIGNUP + "'].post.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.paths['" + SIGNUP + "'].post.responses['201'].content.*.schema.$ref")
						.value(contains("#/components/schemas/SignupResponse")))
				.andExpect(jsonPath("$.paths['" + RESET_REQUEST + "'].post.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.paths['" + RESET_CONFIRM + "'].post.tags[0]").value("Auth"))
				.andExpect(jsonPath("$.paths['" + RESET_CONFIRM + "'].post.responses['204'].content").doesNotExist())
				.andExpect(jsonPath("$.paths['" + RESET_CONFIRM + "'].post.responses['204'].description").isNotEmpty())
				.andExpect(jsonPath("$.components.schemas.SignupResponse.properties.keys()",
						containsInAnyOrder("user_id", "nickname", "email", "onboarding_required")))
				.andExpect(jsonPath("$.components.schemas.SignupRequest.properties.keys()",
						containsInAnyOrder("nickname", "email", "password", "password_confirm", "agreements")))
				.andExpect(jsonPath("$.components.schemas.ResetRequest.properties.email").exists())
				.andExpect(jsonPath("$.components.schemas.ResetConfirmation.properties.keys()",
						containsInAnyOrder("token", "new_password", "new_password_confirm")))
				.andExpect(jsonPath("$.components.schemas.ResetConfirmation.required",
						containsInAnyOrder("token", "new_password", "new_password_confirm")));
	}

	@Test
	void availabilityReflectsSignupAndOptionalAgreementIsPersisted() throws Exception {
		mvc.perform(get(AVAILABILITY).param("email", "  User@Example.com  "))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value("user@example.com"))
				.andExpect(jsonPath("$.available").value(true));

		signup(payload("효진", "User@Example.com", PASSWORD, PASSWORD, AGREEMENTS))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.user_id").isNumber())
				.andExpect(jsonPath("$.nickname").value("효진"))
				.andExpect(jsonPath("$.email").value("user@example.com"))
				.andExpect(jsonPath("$.onboarding_required").value(true))
				.andExpect(cookie().doesNotExist("SESSION"))
				.andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());

		mvc.perform(get(AVAILABILITY).param("email", "USER@example.com"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.available").value(false));

		jdbc.queryForObject("""
				SELECT password_hash, terms_agreed, privacy_agreed, location_agreed
				FROM users WHERE email = ?
				""", (row, index) -> {
			String hash = row.getString("password_hash");
			assertThat(hash).isNotEqualTo(PASSWORD);
			assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();
			assertThat(row.getBoolean("terms_agreed")).isTrue();
			assertThat(row.getBoolean("privacy_agreed")).isTrue();
			assertThat(row.getBoolean("location_agreed")).isFalse();
			return hash;
		}, "user@example.com");
	}

	@Test
	void signupWithoutAvailabilityCheckRejectsDuplicate() throws Exception {
		String body = payload("효진", "duplicate@example.com", PASSWORD, PASSWORD, AGREEMENTS);
		signup(body).andExpect(status().isCreated());
		signup(body).andExpect(status().isConflict())
				.andExpect(jsonPath("$.error_code").value("EMAIL_ALREADY_EXISTS"))
				.andExpect(jsonPath("$.message").isNotEmpty());
		assertThat(userCount("duplicate@example.com")).isEqualTo(1);
	}

	@Test
	void concurrentSignupsSaveOnlyOneUser() throws Exception {
		String body = payload("효진", "concurrent@example.com", PASSWORD, PASSWORD, AGREEMENTS);
		CountDownLatch start = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var first = executor.submit(() -> concurrentSignup(start, body));
			var second = executor.submit(() -> concurrentSignup(start, body));
			start.countDown();
			assertThat(first.get(15, TimeUnit.SECONDS)).isIn(201, 409);
			assertThat(second.get(15, TimeUnit.SECONDS)).isIn(201, 409);
			assertThat(first.get() + second.get()).isEqualTo(201 + 409);
		}
		assertThat(userCount("concurrent@example.com")).isEqualTo(1);
	}

	@Test
	void authEndpointsKeepTheMalformedJsonErrorContract() throws Exception {
		for (String endpoint : new String[] {SIGNUP, LOGIN, RESET_REQUEST, RESET_CONFIRM}) {
			mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content("{"))
					.andExpect(status().is(422))
					.andExpect(content().json("""
							{"error_code":"INVALID_REQUEST","message":"요청 본문이 올바르지 않습니다."}
							""", org.springframework.test.json.JsonCompareMode.STRICT));
		}
	}

	@Test
	void csrfRejectionRemainsInSpringSecurity() throws Exception {
		mvc.perform(post(ME)).andExpect(status().isForbidden());
	}

	@Test
	void bothEndpointsRejectInvalidEmail() throws Exception {
		mvc.perform(get(AVAILABILITY).param("email", "bad-email"))
				.andExpect(status().is(422))
				.andExpect(jsonPath("$.error_code").value("INVALID_EMAIL_FORMAT"));
		mvc.perform(get(AVAILABILITY))
				.andExpect(status().is(422))
				.andExpect(jsonPath("$.error_code").value("INVALID_EMAIL_FORMAT"));
		signup(payload("효진", "bad-email", PASSWORD, PASSWORD, AGREEMENTS))
				.andExpect(status().is(422))
				.andExpect(jsonPath("$.error_code").value("INVALID_EMAIL_FORMAT"))
				.andExpect(jsonPath("$.message").isNotEmpty());
	}

	@ParameterizedTest
	@MethodSource("invalidInputs")
	void invalidInputDoesNotCreateUser(String nickname, String password, String confirmation, String agreements)
			throws Exception {
		signup(payload(nickname, "invalid@example.com", password, confirmation, agreements))
				.andExpect(status().is(422))
				.andExpect(jsonPath("$.error_code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.message").isNotEmpty());
		assertThat(userCount("invalid@example.com")).isZero();
	}

	private static Stream<Arguments> invalidInputs() {
		return Stream.of(
				Arguments.of("효", PASSWORD, PASSWORD, AGREEMENTS),
				Arguments.of("abcdefghijk", PASSWORD, PASSWORD, AGREEMENTS),
				Arguments.of("효진", "abc123", "abc123", AGREEMENTS),
				Arguments.of("효진", "password", "password", AGREEMENTS),
				Arguments.of("효진", "12345678", "12345678", AGREEMENTS),
				Arguments.of("효진", PASSWORD, "password456", AGREEMENTS),
				Arguments.of("효진", PASSWORD, PASSWORD, "{\"terms\":false,\"privacy\":true,\"location\":false}"),
				Arguments.of("효진", PASSWORD, PASSWORD, "{\"terms\":true,\"privacy\":false,\"location\":false}"),
				Arguments.of("효진", PASSWORD, PASSWORD, "null"));
	}

	private String issueResetToken(String email) throws Exception {
		signup(payload("효진", email, PASSWORD, PASSWORD, AGREEMENTS)).andExpect(status().isCreated());
		requestReset(email).andExpect(status().isOk());
		return mailedToken(email);
	}

	private String mailedToken(String email) {
		ArgumentCaptor<SimpleMailMessage> message = ArgumentCaptor.forClass(SimpleMailMessage.class);
		verify(mailSender, timeout(5000)).send(message.capture());
		SimpleMailMessage sent = message.getValue();
		assertThat(sent.getTo()).containsExactly(email);
		assertThat(sent.getFrom()).isEqualTo("reset@example.test");
		String prefix = "https://frontend.example.test/recover?source=email&token=";
		String body = sent.getText();
		assertThat(body != null && body.contains(prefix)).isTrue();
		return body.substring(body.indexOf(prefix) + prefix.length());
	}

	private ResultActions requestReset(String email) throws Exception {
		return mvc.perform(post(RESET_REQUEST).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"email":"%s"}
						""".formatted(email)));
	}

	private ResultActions confirmReset(String token, String password, String confirmation) throws Exception {
		return mvc.perform(post(RESET_CONFIRM).contentType(MediaType.APPLICATION_JSON).content("""
				{"token":"%s","new_password":"%s","new_password_confirm":"%s"}
				""".formatted(token, password, confirmation)));
	}

	private int concurrentConfirm(CountDownLatch start, String token, String password) throws Exception {
		assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
		return confirmReset(token, password, password).andReturn().getResponse().getStatus();
	}

	private void assertPassword(String email, String password) {
		String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
		assertThat(passwordEncoder.matches(password, hash)).isTrue();
	}

	private static String tokenHash(String token) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
				.digest(token.getBytes(StandardCharsets.US_ASCII)));
	}

	private ResultActions signup(String body) throws Exception {
		return mvc.perform(post(SIGNUP).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions login(String email, String password) throws Exception {
		return mvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content(loginPayload(email, password)));
	}

	private static String loginPayload(String email, String password) {
		return """
				{"email":"%s","password":"%s"}
				""".formatted(email, password);
	}

	private int concurrentSignup(CountDownLatch start, String body) throws Exception {
		assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
		ResultActions response = signup(body);
		int status = response.andReturn().getResponse().getStatus();
		if (status == 409) {
			response.andExpect(jsonPath("$.error_code").value("EMAIL_ALREADY_EXISTS"));
		}
		return status;
	}

	private Long userCount(String email) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Long.class, email);
	}

	private static String payload(String nickname, String email, String password, String confirmation, String agreements) {
		return """
				{"nickname":"%s","email":"%s","password":"%s","password_confirm":"%s","agreements":%s}
				""".formatted(nickname, email, password, confirmation, agreements);
	}
}
