package com.evenu.evenu_server.user;

import com.evenu.evenu_server.auth.AuthSession;
import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/members/me")
@Tag(name = "Member")
class MemberAccountController {

	private final MemberAccountService members;
	private final AuthSession sessions;

	MemberAccountController(MemberAccountService members, AuthSession sessions) {
		this.members = members;
		this.sessions = sessions;
	}

	@GetMapping
	@Operation(summary = "내 정보 조회")
	Profile me(@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		var member = members.account(required(principal));
		return new Profile(member.getId(), member.getNickname(), member.getEmail(), principal.loginType());
	}

	@PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "닉네임 수정", description = "기존 약속방에는 참여 당시 닉네임을 표시합니다.")
	Renamed rename(@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
			content = @Content(schema = @Schema(implementation = NicknameRequest.class))) @RequestBody JsonNode body,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		if (!body.isObject() || body.size() != 1 || !body.path("nickname").isString()) {
			throw new BusinessException(ErrorCode.INVALID_REQUEST, "nickname만 수정할 수 있습니다.");
		}
		return new Renamed(required(principal).userId(), members.rename(principal, body.path("nickname").stringValue()));
	}

	@PatchMapping(path = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "이메일 세션의 비밀번호 변경", description = "성공 시 모든 기존 로그인 세션을 무효화합니다.")
	void password(@RequestBody PasswordChange body, @Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
		members.changePassword(required(principal), body.current(), body.password(), body.confirmation());
		sessions.end(request, response, authentication);
	}

	@DeleteMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "회원 탈퇴", description = "이메일 세션과 현재 비밀번호가 필요합니다. 카카오 재인증은 후속 기능입니다.")
	void withdraw(@RequestBody(required = false) Withdrawal body,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal,
			@Parameter(hidden = true) Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
		members.withdraw(required(principal), body == null ? null : body.password());
		sessions.end(request, response, authentication);
	}

	private static AuthenticatedUser required(AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		return principal;
	}

	record NicknameRequest(@Schema(minLength = 2, maxLength = 10, requiredMode = Schema.RequiredMode.REQUIRED) String nickname) {
	}

	record Profile(@JsonProperty("member_id") long memberId, String nickname, String email,
			@JsonProperty("login_type") String loginType) {
	}

	record Renamed(@JsonProperty("member_id") long memberId, String nickname) {
	}

	record PasswordChange(@JsonProperty("current_password") @Schema(format = "password") String current,
			@JsonProperty("new_password") @Schema(format = "password") String password,
			@JsonProperty("new_password_confirm") @Schema(format = "password") String confirmation) {
	}

	record Withdrawal(@JsonProperty("current_password") @Schema(format = "password") String password) {
	}
}
