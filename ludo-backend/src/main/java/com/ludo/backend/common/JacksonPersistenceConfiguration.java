package com.ludo.backend.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class JacksonPersistenceConfiguration {
	@Bean
	ObjectMapper persistenceObjectMapper() {
		return new ObjectMapper();
	}
}
