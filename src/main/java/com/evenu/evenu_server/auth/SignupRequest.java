package com.evenu.evenu_server.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

record SignupRequest(String nickname, String email, String password,
		@JsonProperty("password_confirm") String passwordConfirm, Agreements agreements) {

	record Agreements(Boolean terms, Boolean privacy, Boolean location) {
	}
}
