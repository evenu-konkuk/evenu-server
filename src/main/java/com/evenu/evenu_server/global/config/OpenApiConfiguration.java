package com.evenu.evenu_server.global.config;

import java.util.List;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

	@Bean
	OpenAPI evenuOpenApi() {
		// Swagger requests use the same scheme and host as the served API definition.
		return new OpenAPI().servers(List.of(new Server().url("/")));
	}
}
