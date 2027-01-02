package com.ludo.backend.engine;

import java.util.List;
import java.util.Objects;

public record GameState(
		List<PlayerConfig> players,
		List<TokenState> tokens,
		String currentPlayer,
		GamePhase phase,
		Integer diceValue,
		List<LegalMove> legalMoves,
		int consecutiveSixes,
		int turnNumber,
		String winner,
		String message) {
	public GameState {
		players = List.copyOf(players);
		tokens = List.copyOf(tokens);
		Objects.requireNonNull(currentPlayer, "currentPlayer");
		Objects.requireNonNull(phase, "phase");
		legalMoves = List.copyOf(legalMoves);
		Objects.requireNonNull(message, "message");
	}
}
