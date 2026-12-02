package com.evenu.evenu_server.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
class LoginAttempts {

	private static final int FAILURE_LIMIT = 5;
	private static final String LOCK_DURATION_SECONDS = Long.toString(Duration.ofMinutes(10).toSeconds());
	private static final RedisScript<Long> RECORD_ATTEMPT = RedisScript.of("""
			local state = redis.call('GET', KEYS[1])
			if state == 'locked' then
				return 1
			end
			if ARGV[1] == 'true' then
				redis.call('DEL', KEYS[1])
				return 0
			end
			local failures = (tonumber(state) or 0) + 1
			if failures >= tonumber(ARGV[2]) then
				redis.call('SET', KEYS[1], 'locked', 'EX', ARGV[3])
				return 1
			end
			redis.call('SET', KEYS[1], failures, 'EX', ARGV[3])
			return 0
			""", Long.class);

	private final StringRedisTemplate redis;

	LoginAttempts(StringRedisTemplate redis) {
		this.redis = redis;
	}

	boolean isLockedAfterAttempt(String email, boolean passwordMatches) {
		Long result = redis.execute(RECORD_ATTEMPT, List.of("evenu:auth:login:" + emailHash(email)),
				Boolean.toString(passwordMatches), Integer.toString(FAILURE_LIMIT), LOCK_DURATION_SECONDS);
		if (result == null) {
			throw new IllegalStateException("Redis did not return a login attempt result");
		}
		return result == 1;
	}

	private static String emailHash(String email) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(email.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}
}
