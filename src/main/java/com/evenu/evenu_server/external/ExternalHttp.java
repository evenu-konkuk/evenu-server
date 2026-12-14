package com.evenu.evenu_server.external;

import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import com.evenu.evenu_server.global.exception.BusinessException;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.UnknownContentTypeException;
import tools.jackson.databind.JsonNode;

@Component
public class ExternalHttp {

	private final RestClient client;

	public ExternalHttp(@Value("${evenu.external.timeout-ms:3000}") long timeoutMs) {
		Duration timeout = Duration.ofMillis(timeoutMs);
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
		factory.setReadTimeout(timeout);
		client = RestClient.builder().requestFactory(factory).build();
	}

	public RestClient client() {
		return client;
	}

	public JsonNode read(RestClient.RequestHeadersSpec<?> request, ErrorCode failure, ErrorCode timeout) {
		return read(request, failure, timeout, failure);
	}

	public JsonNode read(RestClient.RequestHeadersSpec<?> request, ErrorCode failure, ErrorCode timeout, ErrorCode invalid) {
		return read(request.retrieve(), failure, timeout, invalid, failure);
	}

	public JsonNode read(RestClient.ResponseSpec request, ErrorCode failure, ErrorCode timeout, ErrorCode invalid,
			ErrorCode connection) {
		try {
			JsonNode response = request.body(JsonNode.class);
			if (response == null || !response.isObject()) {
				throw new BusinessException(invalid);
			}
			return response;
		} catch (RestClientException exception) {
			if (exception instanceof UnknownContentTypeException) {
				throw new BusinessException(invalid);
			}
			for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
				if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException
						|| cause instanceof java.util.concurrent.TimeoutException) {
					throw new Timeout(timeout, cause instanceof HttpConnectTimeoutException
							? TimeoutKind.CONNECT_TIMEOUT : TimeoutKind.RESPONSE_TIMEOUT);
				}
				if (cause instanceof tools.jackson.core.JacksonException
						|| cause instanceof org.springframework.http.converter.HttpMessageConversionException) {
					throw new BusinessException(invalid);
				}
			}
			throw new BusinessException(exception instanceof ResourceAccessException ? connection : failure);
		}
	}

	public enum TimeoutKind {
		CONNECT_TIMEOUT,
		RESPONSE_TIMEOUT
	}

	public static final class Timeout extends BusinessException {
		private final TimeoutKind kind;

		private Timeout(ErrorCode code, TimeoutKind kind) {
			super(code);
			this.kind = kind;
		}

		public TimeoutKind kind() {
			return kind;
		}
	}
}
