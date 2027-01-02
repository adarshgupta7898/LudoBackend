package com.ludo.backend.engine;

import java.util.Objects;

public record MoveResult(GameState state, boolean accepted, int captured, boolean finished) {
	public MoveResult {
		Objects.requireNonNull(state, "state");
	}
}
