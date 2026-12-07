package com.evenu.evenu_server.auth;

import java.io.IOException;
import java.util.Objects;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

class AccountSessionFilter extends OncePerRequestFilter {

	private final JdbcTemplate jdbc;
	private final AuthSession sessions;

	AccountSessionFilter(JdbcTemplate jdbc, AuthSession sessions) {
		this.jdbc = jdbc;
		this.sessions = sessions;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
			Long version = jdbc.query("SELECT session_version FROM users WHERE id = ?",
					rows -> rows.next() ? rows.getLong(1) : null, user.userId());
			if (!Objects.equals(version, user.sessionVersion())) {
				sessions.end(request, response, authentication);
			}
		}
		chain.doFilter(request, response);
	}
}
