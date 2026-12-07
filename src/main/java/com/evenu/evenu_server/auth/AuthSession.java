package com.evenu.evenu_server.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.stereotype.Component;

@Component
public class AuthSession {

	private final ChangeSessionIdAuthenticationStrategy rotateId = new ChangeSessionIdAuthenticationStrategy();
	private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();
	private final SecurityContextRepository contexts;
	private final CookieHttpSessionIdResolver sessionIds;

	AuthSession(SecurityContextRepository contexts, CookieHttpSessionIdResolver sessionIds) {
		this.contexts = contexts;
		this.sessionIds = sessionIds;
		logout.setSecurityContextRepository(contexts);
	}

	void start(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
		rotateId.onAuthentication(authentication, request, response);
		var context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(authentication);
		SecurityContextHolder.setContext(context);
		contexts.saveContext(context, request, response);
	}

	public void end(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
		boolean hadSession = request.getSession(false) != null;
		logout.logout(request, response, authentication);
		if (!hadSession) {
			sessionIds.expireSession(request, response);
		}
	}
}
