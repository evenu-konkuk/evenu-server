package com.evenu.evenu_server.auth;

import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.global.response.ErrorResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.session.web.http.DefaultCookieSerializer;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class AuthSecurityConfig {

	@Bean
	AuthenticationManager authenticationManager(EmailAuthenticationProvider provider) {
		return new ProviderManager(provider);
	}

	@Bean
	SecurityContextRepository securityContextRepository() {
		return new HttpSessionSecurityContextRepository();
	}

	@Bean
	CookieHttpSessionIdResolver sessionIdResolver() {
		DefaultCookieSerializer cookie = new DefaultCookieSerializer();
		cookie.setCookieName("SESSION");
		cookie.setCookiePath("/");
		cookie.setUseHttpOnlyCookie(true);
		cookie.setUseSecureCookie(true);
		cookie.setSameSite("Lax");

		CookieHttpSessionIdResolver resolver = new CookieHttpSessionIdResolver();
		resolver.setCookieSerializer(cookie);
		return resolver;
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityContextRepository contexts,
			ObjectProvider<KakaoLoginConfiguration> kakaoLogin, JsonMapper json, JdbcTemplate jdbc, AuthSession sessions) {
		KakaoLoginConfiguration kakao = kakaoLogin.getIfAvailable();
		if (kakao != null) {
			http.oauth2Login(kakao::configure);
		}
		var paths = PathPatternRequestMatcher.withDefaults();
		var createMeeting = paths.matcher(HttpMethod.POST, "/api/v1/meetings");
		var joinMember = paths.matcher(HttpMethod.POST, "/api/v1/invitations/{inviteCode}/participants/user");
		var joinGuest = paths.matcher(HttpMethod.POST, "/api/v1/invitations/{inviteCode}/participants/guest");
		var memberApis = new OrRequestMatcher(paths.matcher("/api/v1/members/me/origins"),
				paths.matcher("/api/v1/members/me/origins/{originId}"), paths.matcher("/api/v1/members/me/meetings"),
				paths.matcher("/api/v1/members/me"), paths.matcher("/api/v1/members/me/password"));
		var putParticipantOrigin = paths.matcher(HttpMethod.PUT, "/api/v1/meetings/{meetingId}/participants/me/origin");
		var manageMeeting = new OrRequestMatcher(paths.matcher(HttpMethod.PATCH, "/api/v1/meetings/{meetingId}"),
				paths.matcher(HttpMethod.DELETE, "/api/v1/meetings/{meetingId}"),
				paths.matcher(HttpMethod.DELETE, "/api/v1/meetings/{meetingId}/participants/{participantId}"));
		var startCalculation = paths.matcher(HttpMethod.POST, "/api/v1/meetings/{meetingId}/calculations");
		var confirm = new OrRequestMatcher(paths.matcher(HttpMethod.POST, "/api/v1/meetings/{meetingId}/confirmation"),
				paths.matcher(HttpMethod.DELETE, "/api/v1/meetings/{meetingId}/confirmation"));
		return http
				.addFilterAfter(new AccountSessionFilter(jdbc, sessions), SecurityContextHolderFilter.class)
				.securityContext(security -> security.securityContextRepository(contexts))
				.requestCache(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.csrf(csrf -> csrf.ignoringRequestMatchers(
						"/api/v1/auth/signup",
						"/api/v1/auth/login",
						"/api/v1/auth/logout",
						"/api/v1/auth/password-reset/request",
						"/api/v1/auth/password-reset/confirm")
						.ignoringRequestMatchers(createMeeting, joinMember, joinGuest, memberApis, putParticipantOrigin, manageMeeting, startCalculation, confirm))
				.exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor((request, response, error) -> {
					response.setStatus(ErrorCode.UNAUTHORIZED.status().value());
					response.setContentType(MediaType.APPLICATION_JSON_VALUE);
					json.writeValue(response.getOutputStream(), ErrorResponse.of(ErrorCode.UNAUTHORIZED));
				}, new OrRequestMatcher(createMeeting, joinMember, memberApis, manageMeeting, startCalculation, confirm)))
				.authorizeHttpRequests(requests -> requests.requestMatchers(createMeeting, joinMember, memberApis, manageMeeting, startCalculation, confirm).authenticated()
						.anyRequest().permitAll())
				.build();
	}
}
