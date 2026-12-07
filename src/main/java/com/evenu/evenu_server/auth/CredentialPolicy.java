package com.evenu.evenu_server.auth;

import java.util.regex.Pattern;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;

public final class CredentialPolicy {

	private static final Pattern LETTER = Pattern.compile("[A-Za-z]");
	private static final Pattern DIGIT = Pattern.compile("[0-9]");

	private CredentialPolicy() {
	}

	public static String nickname(String input) {
		String nickname = input == null ? "" : input.strip();
		int length = nickname.codePointCount(0, nickname.length());
		if (length < 2 || length > 10) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "닉네임은 2~10자여야 합니다.");
		}
		return nickname;
	}

	public static boolean validPassword(String password) {
		return password != null && password.codePointCount(0, password.length()) >= 8
				&& LETTER.matcher(password).find() && DIGIT.matcher(password).find();
	}
}
