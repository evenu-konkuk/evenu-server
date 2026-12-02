package com.evenu.evenu_server.auth;

import org.springframework.http.HttpStatus;

class AuthException extends RuntimeException {

	final HttpStatus status;
	final String code;

	AuthException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	static AuthException invalidRequest(String message) {
		return new AuthException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_REQUEST", message);
	}
}
