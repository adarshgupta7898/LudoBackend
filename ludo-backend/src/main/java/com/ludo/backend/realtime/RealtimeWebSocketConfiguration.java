package com.ludo.backend.realtime;

import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@EnableWebSocket
public class RealtimeWebSocketConfiguration implements WebSocketConfigurer {
	private final RealtimeSocketHandler handler;
	private final String allowedOrigins;

	public RealtimeWebSocketConfiguration(RealtimeSocketHandler handler,
			@Value("${ludo.cors.allowed-origins:http://localhost:8081,http://localhost:19006}") String allowedOrigins) {
		this.handler = handler;
		this.allowedOrigins = allowedOrigins;
	}

	@Override
	public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
		String[] origins = Arrays.stream(allowedOrigins.split(","))
				.map(String::trim)
				.filter(origin -> !origin.isBlank())
				.toArray(String[]::new);
		registry.addHandler(handler, "/ws/v1").setAllowedOrigins(origins);
	}

	@org.springframework.context.annotation.Bean
	public ServletServerContainerFactoryBean webSocketContainer() {
		ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
		container.setMaxTextMessageBufferSize(16 * 1024);
		container.setMaxBinaryMessageBufferSize(16 * 1024);
		container.setAsyncSendTimeout(10_000L);
		return container;
	}
}
