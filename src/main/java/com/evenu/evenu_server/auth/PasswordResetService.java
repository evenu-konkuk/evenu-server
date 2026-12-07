package com.evenu.evenu_server.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.user.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PasswordResetService {

	private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(30);
	private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
	private static final SecureRandom RANDOM = new SecureRandom();

	private final AuthService auth;
	private final UserRepository users;
	private final JdbcTemplate jdbc;
	private final PasswordEncoder passwordEncoder;
	private final ApplicationEventPublisher events;

	PasswordResetService(AuthService auth, UserRepository users, JdbcTemplate jdbc,
			PasswordEncoder passwordEncoder, ApplicationEventPublisher events) {
		this.auth = auth;
		this.users = users;
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
		this.events = events;
	}

	@Transactional
	public void request(String input) {
		String email = auth.normalizeEmail(input);
		users.findByEmail(email).ifPresent(user -> {
			byte[] random = new byte[32];
			RANDOM.nextBytes(random);
			String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
			jdbc.update("INSERT INTO password_reset_tokens (token_hash, user_id, expires_at) VALUES (?, ?, ?)",
					hash(token), user.getId(), Timestamp.from(Instant.now().plus(TOKEN_LIFETIME)));
			events.publishEvent(new ResetMail(email, token));
		});
	}

	@Transactional
	public void confirm(String token, String newPassword, String confirmation) {
		AuthService.validatePassword(newPassword, confirmation);
		if (token == null || !TOKEN.matcher(token).matches()) {
			throw invalidToken();
		}
		String hash = hash(token);
		ResetToken stored = jdbc.query("""
				SELECT user_id, expires_at, used_at FROM password_reset_tokens
				WHERE token_hash = ? FOR UPDATE
				""", (row, index) -> new ResetToken(row.getLong("user_id"),
					row.getTimestamp("expires_at").toInstant(), row.getTimestamp("used_at") != null), hash)
				.stream().findFirst().orElseThrow(PasswordResetService::invalidToken);
		Instant now = Instant.now();
		if (stored.used() || !stored.expiresAt().isAfter(now)) {
			throw invalidToken();
		}
		int changed = jdbc.update("""
				UPDATE users SET password_hash=?, session_version=session_version+1 WHERE id=?
				""", passwordEncoder.encode(newPassword), stored.userId());
		if (changed == 0) {
			throw invalidToken();
		}
		jdbc.update("UPDATE password_reset_tokens SET used_at = ? WHERE token_hash = ?", Timestamp.from(now), hash);
		events.publishEvent(new MemberSessionsRevoked(stored.userId()));
	}

	private static String hash(String token) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(token.getBytes(StandardCharsets.US_ASCII)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static BusinessException invalidToken() {
		return new BusinessException(ErrorCode.INVALID_REQUEST, "유효하지 않거나 만료된 비밀번호 재설정 토큰입니다.");
	}

	private record ResetToken(long userId, Instant expiresAt, boolean used) {
	}

	record ResetMail(String email, String token) {
		@Override
		public String toString() {
			return "ResetMail[redacted]";
		}
	}
}
