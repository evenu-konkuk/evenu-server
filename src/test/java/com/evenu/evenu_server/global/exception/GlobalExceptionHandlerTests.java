package com.evenu.evenu_server.global.exception;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTests {

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ValidationController())
			.setControllerAdvice(new GlobalExceptionHandler()).build();

	@Test
	void mvcInputValidationUsesTheCommonErrorBody() throws Exception {
		String expected = """
				{"error_code":"INVALID_REQUEST","message":"잘못된 요청입니다."}
				""";
		mvc.perform(post("/validation").contentType(MediaType.APPLICATION_JSON).content("""
						{"name":""}
						"""))
				.andExpect(status().is(422))
				.andExpect(content().json(expected, JsonCompareMode.STRICT));
		mvc.perform(get("/validation").param("count", "0"))
				.andExpect(status().is(422))
				.andExpect(content().json(expected, JsonCompareMode.STRICT));
	}

	@Test
	void unexpectedExceptionsReturnOnlyTheGenericError() throws Exception {
		mvc.perform(get("/unexpected"))
				.andExpect(status().isInternalServerError())
				.andExpect(content().json("""
						{"error_code":"INTERNAL_SERVER_ERROR","message":"서버 오류가 발생했습니다."}
						""", JsonCompareMode.STRICT));
	}

	@Test
	void declaredHttpStatusRemainsUnderMvcControl() throws Exception {
		mvc.perform(get("/declared-status")).andExpect(status().isBadRequest());
	}

	@RestController
	static class ValidationController {

		@PostMapping("/validation")
		void body(@Valid @RequestBody Input body) {
		}

		@GetMapping("/validation")
		void parameter(@Min(1) @RequestParam("count") int count) {
		}

		@GetMapping("/unexpected")
		void unexpected() {
			throw new IllegalStateException("internal exception detail");
		}

		@GetMapping("/declared-status")
		void declaredStatus() {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}

		record Input(@NotBlank String name) {
		}
	}
}
