package com.ludo.backend.engine;

import java.util.Objects;

public record PlayerConfig(String id, BoardColor color, PlayerType type, String name) {
	public PlayerConfig {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(color, "color");
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(name, "name");
		if (id.isBlank()) {
			throw new IllegalArgumentException("Player ID must not be blank");
		}
	}
}
