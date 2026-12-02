package com.evenu.evenu_server.auth;

import com.evenu.evenu_server.auth.EmailAuthenticationProvider.LoginPrincipal;
import com.evenu.evenu_server.user.UserRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth")
class AuthController {

	private final AuthService auth;
	private final PasswordResetService passwordReset;
	private final AuthenticationManager authenticationManager;
	private final AuthSession session;
	private final UserRepository users;

	AuthController(AuthService auth, PasswordResetService passwordReset, AuthenticationManager authenticationManager,
			AuthSession session, UserRepository users) {
		this.auth = auth;
		this.passwordReset = passwordReset;
		this.authenticationManager = authenticationManager;
		this.session = session;
		this.users = users;
	}

	@GetMapping("/email-availability")
	@Operation(summary = "이메일 중복 확인")
	AuthService.EmailAvailability emailAvailability(
			@Parameter(required = true) @RequestParam(name = "email", required = false) String email) {
		return auth.emailAvailability(email);
	}

	@PostMapping("/signup")
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "이메일 회원가입")
	SignupResponse signup(@RequestBody SignupRequest request) {
		AuthService.SignupResult result = auth.signup(request);
		return new SignupResponse(result.userId(), result.nickname(), result.email(), true);
	}

	@PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "이메일 로그인")
	@ApiResponse(responseCode = "200", description = "로그인 완료",
			content = @Content(schema = @Schema(implementation = LoginResponse.class)))
	@ApiResponse(responseCode = "401", description = "이메일 또는 비밀번호 불일치",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	@ApiResponse(responseCode = "429", description = "로그인 시도 횟수 초과로 10분간 잠김",
			content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
	LoginResponse login(@RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
		Authentication authentication = authenticationManager.authenticate(
				UsernamePasswordAuthenticationToken.unauthenticated(body.email(), body.password()));
		session.start(authentication, request, response);
		LoginPrincipal principal = (LoginPrincipal) authentication.getPrincipal();
		return new LoginResponse(principal.userId(), principal.nickname(), principal.loginType(), false);
	}

	@GetMapping("/me")
	@Operation(summary = "현재 로그인 사용자 조회")
	CurrentUserResponse me(@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		if (principal != null) {
			return users.findById(principal.userId())
					.map(user -> new CurrentUserResponse(true,
							new CurrentUser(user.getId(), user.getNickname(), user.getEmail(), principal.loginType())))
					.orElseGet(() -> new CurrentUserResponse(false, null));
		}
		return new CurrentUserResponse(false, null);
	}

	@PostMapping("/logout")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "로그아웃", responses = @ApiResponse(responseCode = "204", description = "로그아웃 완료"))
	void logout(HttpServletRequest request, HttpServletResponse response,
			@Parameter(hidden = true) Authentication authentication) {
		session.end(request, response, authentication);
	}

	@PostMapping("/password-reset/request")
	@Operation(summary = "비밀번호 재설정 요청")
	ResetResponse requestPasswordReset(@RequestBody ResetRequest request) {
		passwordReset.request(request.email());
		return new ResetResponse("입력한 이메일이 가입되어 있다면 비밀번호 재설정 메일을 전송합니다.");
	}

	@PostMapping("/password-reset/confirm")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "비밀번호 재설정 확인", responses = @ApiResponse(responseCode = "204", description = "재설정 완료"))
	void confirmPasswordReset(@RequestBody ResetConfirmation request) {
		passwordReset.confirm(request.token(), request.newPassword(), request.newPasswordConfirm());
	}

	@ExceptionHandler(AuthException.class)
	ResponseEntity<ErrorResponse> authError(AuthException exception) {
		return ResponseEntity.status(exception.status).body(new ErrorResponse(exception.code, exception.getMessage()));
	}

	@ExceptionHandler(BadCredentialsException.class)
	ResponseEntity<ErrorResponse> badCredentials(BadCredentialsException exception) {
		return authError(new AuthException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", exception.getMessage()));
	}

	@ExceptionHandler(LockedException.class)
	ResponseEntity<ErrorResponse> accountLocked(LockedException exception) {
		return authError(new AuthException(HttpStatus.TOO_MANY_REQUESTS, "ACCOUNT_LOCKED", exception.getMessage()));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<ErrorResponse> invalidBody() {
		return authError(AuthException.invalidRequest("요청 본문이 올바르지 않습니다."));
	}

	record SignupResponse(@JsonProperty("user_id") long userId, String nickname, String email,
			@JsonProperty("onboarding_required") boolean onboardingRequired) {
	}

	record LoginRequest(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "email") String email,
			@Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "password") String password) {
	}

	record LoginResponse(@JsonProperty("user_id") long userId, String nickname,
			@JsonProperty("login_type") String loginType,
			@JsonProperty("onboarding_required") boolean onboardingRequired) {
	}

	record CurrentUserResponse(boolean authenticated,
			@JsonInclude(JsonInclude.Include.ALWAYS)
			@Schema(implementation = NullableCurrentUser.class) CurrentUser user) {
	}

	record CurrentUser(@JsonProperty("user_id") long userId, String nickname, String email,
			@JsonProperty("login_type") String loginType) {
	}

	@Schema(oneOf = {CurrentUser.class, NullUser.class}, types = {"object", "null"})
	interface NullableCurrentUser {
	}

	@Schema(types = "null")
	interface NullUser {
	}

	record ErrorResponse(@JsonProperty("error_code") String errorCode, String message) {
	}

	record ResetRequest(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "email") String email) {
	}

	record ResetResponse(String message) {
	}

	record ResetConfirmation(
			@Schema(requiredMode = Schema.RequiredMode.REQUIRED, accessMode = Schema.AccessMode.WRITE_ONLY)
			String token,
			@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 8, format = "password")
			@JsonProperty("new_password") String newPassword,
			@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 8, format = "password")
			@JsonProperty("new_password_confirm") String newPasswordConfirm) {
	}
}
