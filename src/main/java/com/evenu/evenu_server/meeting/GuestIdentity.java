package com.evenu.evenu_server.meeting;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.regex.Pattern;

import org.springframework.http.ResponseCookie;

final class GuestIdentity {

	static final String COOKIE_NAME = "__Host-EVENU_GUEST";
	private static final Pattern TOKEN_FORMAT = Pattern.compile("[0-9a-f]{64}");
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final HexFormat HEX = HexFormat.of();

	private GuestIdentity() {
	}

	static String issue() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return HEX.formatHex(bytes);
	}

	static String hash(String token) {
		if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
			return null;
		}
		try {
			return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	static String cookie(String token) {
		return ResponseCookie.from(COOKIE_NAME, token).httpOnly(true).secure(true).path("/")
				.sameSite("Lax").maxAge(Duration.ofDays(400)).build().toString();
	}
}
