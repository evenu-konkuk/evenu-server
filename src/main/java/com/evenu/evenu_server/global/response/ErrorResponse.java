package com.evenu.evenu_server.global.response;

import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;

public record ErrorResponse(@JsonProperty("error_code") String errorCode, String message) {

	public static ErrorResponse of(ErrorCode code) {
		return of(code, code.message());
	}

	public static ErrorResponse of(ErrorCode code, String message) {
		return new ErrorResponse(code.name(), message);
	}
}
