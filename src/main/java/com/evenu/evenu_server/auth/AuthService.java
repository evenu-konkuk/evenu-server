package com.evenu.evenu_server.auth;

import java.util.Locale;
import java.util.regex.Pattern;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService {

	private static final Pattern LETTER = Pattern.compile("[A-Za-z]");
	private static final Pattern DIGIT = Pattern.compile("[0-9]");

	private final UserRepository users;
	private final PasswordEncoder passwordEncoder;
	private final Validator validator;

	AuthService(UserRepository users, PasswordEncoder passwordEncoder, Validator validator) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.validator = validator;
	}

	EmailAvailability emailAvailability(String input) {
		String email = normalizeEmail(input);
		return new EmailAvailability(email, !users.existsByEmail(email));
	}

	@Transactional
	public SignupResult signup(SignupRequest request) {
		String email = normalizeEmail(request.email());
		String nickname = validateNickname(request.nickname());
		validatePassword(request.password(), request.passwordConfirm());
		SignupRequest.Agreements agreements = validateAgreements(request.agreements());

		User user = new User(nickname, email, passwordEncoder.encode(request.password()),
				agreements.terms(), agreements.privacy(), agreements.location());
		try {
			users.saveAndFlush(user);
		} catch (DataIntegrityViolationException exception) {
			if (exception.getCause() instanceof ConstraintViolationException violation
					&& violation.getConstraintName() != null
					&& violation.getConstraintName().toLowerCase(Locale.ROOT).contains("uk_members_email")) {
				throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
			}
			throw exception;
		}
		return new SignupResult(user.getId(), nickname, email);
	}

	String normalizeEmail(String input) {
		String email = input == null ? null : input.strip().toLowerCase(Locale.ROOT);
		if (!validator.validate(new EmailAddress(email)).isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_EMAIL_FORMAT);
		}
		return email;
	}

	private static String validateNickname(String input) {
		String nickname = input == null ? "" : input.strip();
		int length = nickname.codePointCount(0, nickname.length());
		if (length < 2 || length > 10) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "닉네임은 2~10자여야 합니다.");
		}
		return nickname;
	}

	static void validatePassword(String password, String confirmation) {
		if (password == null || password.codePointCount(0, password.length()) < 8
				|| !LETTER.matcher(password).find() || !DIGIT.matcher(password).find()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "비밀번호는 영문과 숫자를 포함해 8자 이상이어야 합니다.");
		}
		if (!password.equals(confirmation)) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "비밀번호 확인이 일치하지 않습니다.");
		}
	}

	private static SignupRequest.Agreements validateAgreements(SignupRequest.Agreements agreements) {
		if (agreements == null || !Boolean.TRUE.equals(agreements.terms()) || !Boolean.TRUE.equals(agreements.privacy())) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "이용약관과 개인정보 처리방침에 동의해야 합니다.");
		}
		if (agreements.location() == null) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "위치정보 약관 동의 여부를 입력해야 합니다.");
		}
		return agreements;
	}

	private record EmailAddress(@NotBlank @Email @Size(max = 254) String value) {
	}

	record EmailAvailability(String email, boolean available) {
	}

	record SignupResult(long userId, String nickname, String email) {
	}
}
