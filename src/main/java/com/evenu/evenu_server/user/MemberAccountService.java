package com.evenu.evenu_server.user;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.auth.CredentialPolicy;
import com.evenu.evenu_server.auth.MemberSessionsRevoked;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.meeting.MeetingAccountCleanup;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MemberAccountService {

	private final UserRepository users;
	private final JdbcTemplate jdbc;
	private final PasswordEncoder encoder;
	private final MeetingAccountCleanup cleanup;
	private final ApplicationEventPublisher events;

	MemberAccountService(UserRepository users, JdbcTemplate jdbc, PasswordEncoder encoder,
			MeetingAccountCleanup cleanup, ApplicationEventPublisher events) {
		this.users = users;
		this.jdbc = jdbc;
		this.encoder = encoder;
		this.cleanup = cleanup;
		this.events = events;
	}

	User account(AuthenticatedUser principal) {
		return users.findById(principal.userId()).filter(user -> user.getSessionVersion() == principal.sessionVersion())
				.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
	}

	@Transactional
	public String rename(AuthenticatedUser principal, String value) {
		String nickname = CredentialPolicy.nickname(value);
		lockAccount(principal);
		jdbc.update("UPDATE users SET nickname=? WHERE id=?", nickname, principal.userId());
		return nickname;
	}

	@Transactional
	public void changePassword(AuthenticatedUser principal, String current, String password, String confirmation) {
		if (!"EMAIL".equals(principal.loginType())) {
			throw new BusinessException(ErrorCode.PASSWORD_CHANGE_UNAVAILABLE);
		}
		verify(current, lockAccount(principal));
		if (!CredentialPolicy.validPassword(password)) {
			throw new BusinessException(ErrorCode.INVALID_NEW_PASSWORD);
		}
		if (!password.equals(confirmation)) {
			throw new BusinessException(ErrorCode.PASSWORD_CONFIRM_MISMATCH);
		}
		jdbc.update("UPDATE users SET password_hash=?, session_version=session_version+1 WHERE id=?",
				encoder.encode(password), principal.userId());
		jdbc.update("DELETE FROM password_reset_tokens WHERE user_id=?", principal.userId());
		events.publishEvent(new MemberSessionsRevoked(principal.userId()));
	}

	@Transactional
	public void withdraw(AuthenticatedUser principal, String password) {
		if (!"EMAIL".equals(principal.loginType())) {
			throw new BusinessException(ErrorCode.ACCOUNT_REAUTHENTICATION_REQUIRED);
		}
		verify(password, lockAccount(principal));
		cleanup.withdraw(principal.userId());
		jdbc.update("DELETE FROM users WHERE id=?", principal.userId());
		events.publishEvent(new MemberSessionsRevoked(principal.userId()));
	}

	private String lockAccount(AuthenticatedUser principal) {
		return jdbc.query("SELECT password_hash, session_version FROM users WHERE id=? FOR UPDATE", rows -> {
			if (!rows.next() || rows.getLong("session_version") != principal.sessionVersion()) {
				throw new BusinessException(ErrorCode.UNAUTHORIZED);
			}
			return rows.getString("password_hash");
		}, principal.userId());
	}

	private void verify(String supplied, String stored) {
		if (supplied == null || !encoder.matches(supplied, stored)) {
			throw new BusinessException(ErrorCode.CURRENT_PASSWORD_INCORRECT);
		}
	}
}
