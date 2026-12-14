package com.evenu.evenu_server.auth;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.user.User;
import com.evenu.evenu_server.user.UserRepository;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/kakao/signup")
@ConditionalOnProperty(prefix = "evenu.kakao", name = "enabled", havingValue = "true")
class KakaoSignup {

	private static final String ATTRIBUTE = KakaoSignup.class.getName() + ".pending";
	private final AuthService auth;
	private final AuthSession sessions;
	private final UserRepository users;

	KakaoSignup(AuthService auth, AuthSession sessions, UserRepository users) {
		this.auth = auth;
		this.sessions = sessions;
		this.users = users;
	}

	static void begin(HttpServletRequest request, Required required) {
		request.getSession();
		request.changeSessionId();
		request.getSession(false).setAttribute(ATTRIBUTE, required.pending);
	}

	static void clear(HttpServletRequest request) {
		var session = request.getSession(false);
		if (session != null) {
			session.removeAttribute(ATTRIBUTE);
		}
	}

	@GetMapping
	@Operation(summary = "카카오 최초 가입 준비", description = "OAuth를 마친 브라우저 세션에 기본 닉네임과 가입 POST용 CSRF 토큰을 반환합니다.")
	ResponseEntity<SignupProfile> profile(HttpServletRequest request, CsrfToken csrf,
			@AuthenticationPrincipal AuthenticatedUser principal) {
		var pending = pending(request, principal);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new SignupProfile(pending.nickname(), csrf.getHeaderName(), csrf.getToken()));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "카카오 최초 가입 완료", description = "같은 세션의 CSRF 헤더와 필수 약관 동의가 필요합니다. 닉네임을 생략하면 기본 닉네임을 사용합니다.")
	ResponseEntity<AuthController.LoginResponse> complete(@RequestBody CompleteSignup body, HttpServletRequest request,
			HttpServletResponse response, @AuthenticationPrincipal AuthenticatedUser principal) {
		var pending = pending(request, principal);
		User user;
		try {
			user = auth.signupKakao(pending.kakaoId(), body.nickname() == null ? pending.nickname() : body.nickname(), body.agreements());
		} catch (DataIntegrityViolationException exception) {
			if (users.findByKakaoUserId(pending.kakaoId()).isEmpty()) {
				throw exception;
			}
			clear(request);
			throw new BusinessException(ErrorCode.KAKAO_SIGNUP_ALREADY_COMPLETED);
		}
		clear(request);
		var authentication = UsernamePasswordAuthenticationToken.authenticated(
				new KakaoLoginConfiguration.KakaoPrincipal(user.getId(), user.getSessionVersion()), null, List.of());
		sessions.start(authentication, request, response);
		return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
				.body(new AuthController.LoginResponse(user.getId(), user.getNickname(), "KAKAO", true));
	}

	private static Pending pending(HttpServletRequest request, AuthenticatedUser principal) {
		var session = request.getSession(false);
		if (principal == null && session != null && session.getAttribute(ATTRIBUTE) instanceof Pending signup
				&& Instant.now().isBefore(signup.expiresAt())) {
			return signup;
		}
		clear(request);
		throw new BusinessException(ErrorCode.KAKAO_SIGNUP_SESSION_REQUIRED);
	}

	private static String nickname(Object account) {
		if (account instanceof Map<?, ?> fields && fields.get("profile") instanceof Map<?, ?> profile
				&& profile.get("nickname") instanceof String kakaoNickname) {
			var clean = kakaoNickname.strip();
			int length = clean.codePointCount(0, clean.length());
			if (length >= 2) {
				return clean.substring(0, clean.offsetByCodePoints(0, Math.min(10, length)));
			}
		}
		return "카카오 회원";
	}

	static final class Required extends OAuth2AuthenticationException {
		private final Pending pending;

		Required(long kakaoId, Object account) {
			super("kakao_signup_required");
			pending = new Pending(kakaoId, nickname(account), Instant.now().plusSeconds(600));
		}
	}

	private record Pending(long kakaoId, String nickname, Instant expiresAt) implements Serializable {
	}

	record SignupProfile(String nickname, @JsonProperty("csrf_header") String csrfHeader,
			@JsonProperty("csrf_token") String csrfToken) {
	}

	record CompleteSignup(String nickname, SignupRequest.Agreements agreements) {
	}
}
