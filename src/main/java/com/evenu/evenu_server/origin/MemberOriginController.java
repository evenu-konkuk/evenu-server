package com.evenu.evenu_server.origin;

import java.util.List;

import com.evenu.evenu_server.auth.AuthenticatedUser;
import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import com.evenu.evenu_server.origin.MemberOriginService.MemberOrigin;
import com.evenu.evenu_server.origin.MemberOriginService.OriginRequest;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/members/me/origins")
@Tag(name = "Origin")
class MemberOriginController {

	private final MemberOriginService origins;

	MemberOriginController(MemberOriginService origins) {
		this.origins = origins;
	}

	@GetMapping
	@Operation(summary = "회원 출발지 목록")
	OriginList list(@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		return new OriginList(origins.list(id(principal)));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "회원 출발지 등록")
	OriginCreated create(@RequestBody OriginRequest request,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		return new OriginCreated(origins.create(id(principal), request));
	}

	@PutMapping(path = "/{originId}", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "회원 출발지 전체 수정")
	void update(@PathVariable("originId") long originId, @RequestBody OriginRequest request,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		origins.update(id(principal), originId, request);
	}

	@DeleteMapping("/{originId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "회원 출발지 삭제", description = "기본 항목을 삭제해도 다른 항목을 자동 지정하지 않습니다.")
	void delete(@PathVariable("originId") long originId,
			@Parameter(hidden = true) @AuthenticationPrincipal AuthenticatedUser principal) {
		origins.delete(id(principal), originId);
	}

	private static long id(AuthenticatedUser principal) {
		if (principal == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		return principal.userId();
	}

	record OriginList(List<MemberOrigin> origins) {
	}

	record OriginCreated(@JsonProperty("origin_id") long originId) {
	}
}
