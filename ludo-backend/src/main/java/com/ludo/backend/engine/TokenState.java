package com.ludo.backend.engine;

import java.util.Objects;

public record TokenState(String id, String owner, BoardColor color, int step) {
	public TokenState {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(owner, "owner");
		Objects.requireNonNull(color, "color");
		if (step < -1 || step > LudoEngine.FINAL_STEP) {
			throw new IllegalArgumentException("Token step must be between yard and finish");
		}
	}
}
