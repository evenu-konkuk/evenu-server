package com.evenu.evenu_server.auth;

interface AuthenticatedUser {

	long userId();

	String loginType();
}
