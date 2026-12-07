package com.evenu.evenu_server.global.exception;

import com.evenu.evenu_server.global.response.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

@RestControllerAdvice
class GlobalExceptionHandler {

	private static final Logger LOGGER = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(BusinessException.class)
	ResponseEntity<ErrorResponse> businessError(BusinessException exception) {
		return ResponseEntity.status(exception.code().status()).contentType(MediaType.APPLICATION_JSON)
				.body(ErrorResponse.of(exception.code(), exception.getMessage()));
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	ResponseEntity<ErrorResponse> invalidInput() {
		return failure(ErrorCode.INVALID_REQUEST);
	}

	@ExceptionHandler(HandlerMethodValidationException.class)
	ResponseEntity<ErrorResponse> invalidMethodArgument(HandlerMethodValidationException exception,
			HttpServletRequest request) {
		return exception.isForReturnValue() ? serverError(exception, request) : invalidInput();
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<ErrorResponse> invalidBody() {
		return ResponseEntity.status(ErrorCode.INVALID_REQUEST.status())
				.body(ErrorResponse.of(ErrorCode.INVALID_REQUEST, "요청 본문이 올바르지 않습니다."));
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<ErrorResponse> unexpected(Exception exception, HttpServletRequest request) throws Exception {
		if (exception instanceof AuthenticationException || exception instanceof AccessDeniedException
				|| exception instanceof org.springframework.web.ErrorResponse
				|| AnnotatedElementUtils.hasAnnotation(exception.getClass(), ResponseStatus.class)) {
			throw exception;
		}
		return serverError(exception, request);
	}

	private ResponseEntity<ErrorResponse> serverError(Exception exception, HttpServletRequest request) {
		LOGGER.error("Unexpected exception while handling {} request", request.getMethod(), exception);
		return failure(ErrorCode.INTERNAL_SERVER_ERROR);
	}

	private ResponseEntity<ErrorResponse> failure(ErrorCode code) {
		return ResponseEntity.status(code.status()).body(ErrorResponse.of(code));
	}
}
