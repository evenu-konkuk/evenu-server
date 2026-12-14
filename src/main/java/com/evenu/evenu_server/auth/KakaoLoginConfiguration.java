package com.evenu.evenu_server.auth;

import java.io.Serializable;
import java.net.URI;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.evenu.evenu_server.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.oauth2.client.OAuth2LoginConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.util.UriComponentsBuilder;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "evenu.kakao", name = "enabled", havingValue = "true")
class KakaoLoginConfiguration {

	private static final Logger LOG = LoggerFactory.getLogger(KakaoLoginConfiguration.class);

	private final UserRepository users;
	private final DefaultOAuth2UserService userInfo = new DefaultOAuth2UserService();
	private final String frontendUrl;

	KakaoLoginConfiguration(UserRepository users, @Value("${evenu.kakao.frontend-success-url}") String frontendUrl) {
		this.users = users;
		this.frontendUrl = httpUrl(frontendUrl, "KAKAO_FRONTEND_SUCCESS_URL");
	}

	@Bean
	ClientRegistrationRepository kakaoClientRegistrationRepository(
			@Value("${evenu.kakao.client-id}") String clientId,
			@Value("${evenu.kakao.client-secret}") String clientSecret,
			@Value("${evenu.kakao.redirect-uri}") String redirectUri) {
		if (clientSecret.isBlank()) {
			throw new IllegalArgumentException("KAKAO_CLIENT_SECRET is required when Kakao login is enabled");
		}
		ClientRegistration kakao = ClientRegistration.withRegistrationId("kakao")
				.clientName("Kakao")
				.clientId(clientId)
				.clientSecret(clientSecret)
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri(httpUrl(redirectUri, "KAKAO_REDIRECT_URI"))
				.authorizationUri("https://kauth.kakao.com/oauth/authorize")
				.tokenUri("https://kauth.kakao.com/oauth/token")
				.userInfoUri("https://kapi.kakao.com/v2/user/me")
				.userNameAttributeName("id")
				.build();
		return new InMemoryClientRegistrationRepository(kakao);
	}

	void configure(OAuth2LoginConfigurer<HttpSecurity> login) {
		login.loginPage("/oauth2/authorization/kakao")
				.authorizedClientRepository(new LoginOnlyAuthorizedClients())
				.userInfoEndpoint(userInfoEndpoint -> userInfoEndpoint.userService(request -> {
					OAuth2User kakaoUser = userInfo.loadUser(request);
					long kakaoId;
					try {
						kakaoId = Long.parseLong(kakaoUser.getName());
					} catch (NumberFormatException exception) {
						throw new OAuth2AuthenticationException("invalid_kakao_user");
					}
					return users.findByKakaoUserId(kakaoId)
							.map(user -> new KakaoPrincipal(user.getId(), user.getSessionVersion()))
							.orElseThrow(() -> new KakaoSignup.Required(kakaoId, kakaoUser.getAttribute("kakao_account")));
				}))
				.successHandler((request, response, authentication) -> {
					KakaoSignup.clear(request);
					response.sendRedirect(frontendUrl);
				})
				.failureHandler((request, response, exception) -> {
					if (exception instanceof KakaoSignup.Required required) {
						KakaoSignup.begin(request, required);
						response.sendRedirect(UriComponentsBuilder.fromUriString(frontendUrl)
								.replaceQueryParam("kakao_signup", "required").build(true).toUriString());
					} else {
						authenticationFailed(request, response, exception);
					}
				});
	}

	private static void authenticationFailed(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException exception) {
		var cookies = request.getCookies();
		boolean sessionCookie = cookies != null && Arrays.stream(cookies).anyMatch(cookie -> "SESSION".equals(cookie.getName()));
		String error = exception instanceof OAuth2AuthenticationException oauth
				? oauth.getError().getErrorCode() : exception.getClass().getSimpleName();
		LOG.warn("kakao_oauth_callback_failure error={} scheme={} host={} session_cookie_present={} http_session_present={}",
				safeField(error, "[A-Za-z0-9_.-]{1,100}"),
				safeField(request.getScheme(), "[A-Za-z][A-Za-z0-9+.-]{0,15}"),
				safeField(request.getServerName(), "[A-Za-z0-9.:%\\[\\]-]{1,253}"),
				sessionCookie, request.getSession(false) != null);
		response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
	}

	private static String safeField(String value, String pattern) {
		return value != null && value.matches(pattern) ? value : "invalid";
	}

	private static String httpUrl(String value, String name) {
		URI uri;
		try {
			uri = URI.create(value);
		} catch (IllegalArgumentException exception) {
			throw new IllegalArgumentException(name + " must be an absolute HTTP(S) URL");
		}
		if (uri.getHost() == null || uri.getUserInfo() != null
				|| !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
			throw new IllegalArgumentException(name + " must be an absolute HTTP(S) URL");
		}
		return uri.toASCIIString();
	}

	record KakaoPrincipal(long userId, long sessionVersion) implements OAuth2User, AuthenticatedUser, Serializable {

		@Override
		public String loginType() {
			return "KAKAO";
		}

		@Override
		public String getName() {
			return Long.toString(userId);
		}

		@Override
		public Map<String, Object> getAttributes() {
			return Map.of("user_id", userId);
		}

		@Override
		public Collection<? extends GrantedAuthority> getAuthorities() {
			return List.of();
		}
	}

	// The app only uses Kakao credentials during the callback.
	private static final class LoginOnlyAuthorizedClients implements OAuth2AuthorizedClientRepository {

		@Override
		public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
				String registrationId, Authentication principal, HttpServletRequest request) {
			return null;
		}

		@Override
		public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication principal,
				HttpServletRequest request, HttpServletResponse response) {
		}

		@Override
		public void removeAuthorizedClient(String registrationId, Authentication principal,
				HttpServletRequest request, HttpServletResponse response) {
		}
	}
}
