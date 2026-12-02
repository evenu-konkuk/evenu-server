package com.evenu.evenu_server.auth;

import java.io.Serializable;
import java.util.List;
import java.util.UUID;

import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class EmailAuthenticationProvider implements AuthenticationProvider {

	private final AuthService auth;
	private final UserRepository users;
	private final PasswordEncoder encoder;
	private final LoginAttempts attempts;
	private final String dummyHash;

	EmailAuthenticationProvider(AuthService auth, UserRepository users, PasswordEncoder encoder, LoginAttempts attempts) {
		this.auth = auth;
		this.users = users;
		this.encoder = encoder;
		this.attempts = attempts;
		this.dummyHash = encoder.encode(UUID.randomUUID().toString());
	}

	@Override
	public Authentication authenticate(Authentication authentication) {
		String email = auth.normalizeEmail((String) authentication.getPrincipal());
		String password = (String) authentication.getCredentials();
		if (password == null) {
			throw AuthException.invalidRequest("비밀번호를 입력해야 합니다.");
		}

		User user = users.findByEmail(email).orElse(null);
		boolean matches = encoder.matches(password, user == null ? dummyHash : user.getPasswordHash()) && user != null;
		if (attempts.isLockedAfterAttempt(email, matches)) {
			throw new LockedException("로그인 시도 횟수를 초과했습니다. 10분 후 다시 시도해 주세요.");
		}
		if (!matches) {
			throw new BadCredentialsException("이메일 또는 비밀번호가 올바르지 않습니다.");
		}
		return UsernamePasswordAuthenticationToken.authenticated(
				new LoginPrincipal(user.getId(), user.getNickname()), null, List.of());
	}

	@Override
	public boolean supports(Class<?> authentication) {
		return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
	}

	record LoginPrincipal(long userId, String nickname) implements AuthenticatedUser, Serializable {
		@Override
		public String loginType() {
			return "EMAIL";
		}
	}
}
