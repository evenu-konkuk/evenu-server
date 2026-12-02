package com.evenu.evenu_server.auth;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.session.web.http.DefaultCookieSerializer;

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
			ObjectProvider<KakaoLoginConfiguration> kakaoLogin) {
		KakaoLoginConfiguration kakao = kakaoLogin.getIfAvailable();
		if (kakao != null) {
			http.oauth2Login(kakao::configure);
		}
		return http
				.securityContext(security -> security.securityContextRepository(contexts))
				.requestCache(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.csrf(csrf -> csrf.ignoringRequestMatchers(
						"/api/v1/auth/signup",
						"/api/v1/auth/login",
						"/api/v1/auth/logout",
						"/api/v1/auth/password-reset/request",
						"/api/v1/auth/password-reset/confirm"))
				.authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
				.build();
	}
}
