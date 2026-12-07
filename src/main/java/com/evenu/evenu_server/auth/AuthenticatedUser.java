package com.evenu.evenu_server.auth;

public interface AuthenticatedUser {

	long userId();

	String loginType();

	default long sessionVersion() {
		return 0;
	}
}
