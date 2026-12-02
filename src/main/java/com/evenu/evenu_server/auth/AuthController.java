package com.evenu.evenu_server.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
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

	AuthController(AuthService auth, PasswordResetService passwordReset) {
		this.auth = auth;
		this.passwordReset = passwordReset;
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

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<ErrorResponse> invalidBody() {
		return authError(AuthException.invalidRequest("요청 본문이 올바르지 않습니다."));
	}

	record SignupResponse(@JsonProperty("user_id") long userId, String nickname, String email,
			@JsonProperty("onboarding_required") boolean onboardingRequired) {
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
