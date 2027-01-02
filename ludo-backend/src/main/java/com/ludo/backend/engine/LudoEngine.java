package com.ludo.backend.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class LudoEngine {
	public static final int TOKEN_COUNT = 4;
	public static final int TRACK_LENGTH = 52;
	public static final int HOME_LANE_LENGTH = 5;
	public static final int FINAL_STEP = 57;
	public static final int ENTRY_ROLL = 6;
	public static final int DICE_SIDES = 6;
	public static final int MAX_CONSECUTIVE_SIXES = 3;
	public static final Set<Integer> SAFE_TRACK_INDICES = Set.of(0, 8, 13, 21, 26, 34, 39, 47);

	private LudoEngine() {
	}

	public static GameState createGame(List<PlayerConfig> players, String startingPlayerId) {
		if (players.size() < 2 || players.size() > 4) {
			throw new IllegalArgumentException("A game requires between two and four players");
		}
		Set<String> playerIds = new HashSet<>();
		Set<BoardColor> colors = new HashSet<>();
		for (PlayerConfig player : players) {
			if (!playerIds.add(player.id()) || !colors.add(player.color())) {
				throw new IllegalArgumentException("Player IDs and colors must be unique");
			}
		}
		if (!playerIds.contains(startingPlayerId)) {
			throw new IllegalArgumentException("Starting player must belong to the game");
		}

		List<TokenState> tokens = new ArrayList<>(players.size() * TOKEN_COUNT);
		for (PlayerConfig player : players) {
			for (int index = 0; index < TOKEN_COUNT; index++) {
				tokens.add(new TokenState(player.id() + "-" + index, player.id(), player.color(), -1));
			}
		}
		PlayerConfig startingPlayer = findPlayer(players, startingPlayerId);
		String message = startingPlayer.type() == PlayerType.HUMAN
				? "Your turn — roll the dice."
				: startingPlayer.name() + " is getting ready…";
		return new GameState(players, tokens, startingPlayerId, GamePhase.ROLL, null, List.of(),
				0, 1, null, message);
	}

	public static List<LegalMove> getLegalMoves(GameState state, String playerId, int roll) {
		if (roll < 1 || roll > DICE_SIDES) {
			return List.of();
		}
		List<LegalMove> moves = new ArrayList<>();
		for (TokenState token : state.tokens()) {
			if (!token.owner().equals(playerId)) {
				continue;
			}
			int destinationStep;
			if (token.step() == -1) {
				if (roll != ENTRY_ROLL) {
					continue;
				}
				destinationStep = 0;
			} else {
				destinationStep = token.step() + roll;
				if (destinationStep > FINAL_STEP) {
					continue;
				}
			}

			Integer destinationIndex = trackIndexForStep(token.color(), destinationStep);
			List<String> opponents = List.of();
			if (destinationIndex != null && !SAFE_TRACK_INDICES.contains(destinationIndex)) {
				List<TokenState> atDestination = state.tokens().stream()
						.filter(other -> !other.owner().equals(playerId))
						.filter(other -> {
							Integer otherIndex = trackIndexForStep(other.color(), other.step());
							return destinationIndex.equals(otherIndex);
						})
						.toList();
				if (atDestination.size() == 1) {
					opponents = List.of(atDestination.get(0).id());
				}
			}
			moves.add(new LegalMove(token.id(), token.step(), destinationStep, destinationIndex,
					opponents, destinationStep == FINAL_STEP));
		}
		return List.copyOf(moves);
	}

	public static GameState passTurn(GameState state, String expectedPlayer, int expectedTurnNumber,
			String message) {
		if (state.phase() != GamePhase.ROLL
				|| state.winner() != null
				|| !state.currentPlayer().equals(expectedPlayer)
				|| state.turnNumber() != expectedTurnNumber) {
			return state;
		}
		return transitionTurn(state, state.currentPlayer(), message);
	}

	public static GameState roll(GameState state, int result) {
		if (state.phase() != GamePhase.ROLL || state.winner() != null
				|| result < 1 || result > DICE_SIDES) {
			return state;
		}
		int sixes = result == ENTRY_ROLL ? state.consecutiveSixes() + 1 : 0;
		if (sixes >= MAX_CONSECUTIVE_SIXES) {
			GameState withRoll = copy(state, state.tokens(), state.currentPlayer(), state.phase(),
					result, state.legalMoves(), 0, state.turnNumber(), state.winner(),
					"Three sixes in a row — turn forfeited.");
			return transitionTurn(withRoll, state.currentPlayer(), withRoll.message());
		}

		List<LegalMove> legalMoves = getLegalMoves(state, state.currentPlayer(), result);
		PlayerConfig current = findPlayer(state.players(), state.currentPlayer());
		boolean human = current != null
				? current.type() == PlayerType.HUMAN
				: state.currentPlayer().equals("human");

		if (legalMoves.isEmpty()) {
			if (result == ENTRY_ROLL) {
				String message = human
						? "No legal move — six earns another roll."
						: current.name() + ": no legal move — six earns another roll.";
				return copy(state, state.tokens(), state.currentPlayer(), GamePhase.ROLL,
						result, List.of(), sixes, state.turnNumber(), state.winner(), message);
			}
			GameState withRoll = copy(state, state.tokens(), state.currentPlayer(), state.phase(),
					result, List.of(), state.consecutiveSixes(), state.turnNumber(), state.winner(),
					"No legal move — turn passed.");
			return transitionTurn(withRoll, state.currentPlayer(), withRoll.message());
		}

		String message = human
				? "Your turn — choose a highlighted token."
				: current.name() + " turn — choose a token.";
		return copy(state, state.tokens(), state.currentPlayer(), GamePhase.MOVE,
				result, legalMoves, sixes, state.turnNumber(), state.winner(), message);
	}

	public static MoveResult applyMove(GameState state, String tokenId) {
		if (state.phase() != GamePhase.MOVE || state.winner() != null) {
			return new MoveResult(state, false, 0, false);
		}
		LegalMove move = state.legalMoves().stream()
				.filter(candidate -> candidate.tokenId().equals(tokenId))
				.findFirst()
				.orElse(null);
		if (move == null) {
			return new MoveResult(state, false, 0, false);
		}

		Set<String> capturedIds = Set.copyOf(move.capturedTokenIds());
		List<TokenState> tokens = state.tokens().stream()
				.map(token -> {
					if (token.id().equals(move.tokenId())) {
						return new TokenState(token.id(), token.owner(), token.color(), move.toStep());
					}
					if (capturedIds.contains(token.id())) {
						return new TokenState(token.id(), token.owner(), token.color(), -1);
					}
					return token;
				})
				.toList();

		PlayerConfig current = findPlayer(state.players(), state.currentPlayer());
		boolean human = current != null
				? current.type() == PlayerType.HUMAN
				: state.currentPlayer().equals("human");
		long finishedByPlayer = tokens.stream()
				.filter(token -> token.owner().equals(state.currentPlayer()))
				.filter(token -> token.step() == FINAL_STEP)
				.count();
		if (finishedByPlayer == TOKEN_COUNT) {
			String message = human
					? "You win! All four tokens are home."
					: current.name() + " wins this round.";
			GameState winningState = copy(state, tokens, state.currentPlayer(), GamePhase.GAME_OVER,
					null, List.of(), state.consecutiveSixes(), state.turnNumber(),
					state.currentPlayer(), message);
			return new MoveResult(winningState, true, capturedIds.size(), move.finishesToken());
		}

		boolean rolledSix = state.diceValue() != null && state.diceValue() == ENTRY_ROLL;
		boolean didCapture = !capturedIds.isEmpty();
		boolean earnsExtraRoll = rolledSix || didCapture || move.finishesToken();
		int nextSixes = earnsExtraRoll && rolledSix ? state.consecutiveSixes() : 0;
		String nextPlayer = earnsExtraRoll
				? state.currentPlayer()
				: nextPlayer(state.players(), state.currentPlayer());
		int nextTurn = earnsExtraRoll ? state.turnNumber() : state.turnNumber() + 1;
		String message = !capturedIds.isEmpty()
				? "Captured! " + (earnsExtraRoll ? "Roll again." : "Next turn.")
				: move.finishesToken()
						? "Token home! " + (earnsExtraRoll ? "Roll again." : "Next turn.")
						: earnsExtraRoll ? "Six — roll again." : "Move complete — next turn.";
		GameState nextState = copy(state, tokens, nextPlayer, GamePhase.ROLL, null,
				List.of(), nextSixes, nextTurn, null, message);
		return new MoveResult(nextState, true, capturedIds.size(), move.finishesToken());
	}

	public static boolean withCurrentPlayer(GameState state, String playerId) {
		return state.currentPlayer().equals(playerId) && state.phase() != GamePhase.GAME_OVER;
	}

	public static Integer trackIndexForStep(BoardColor color, int step) {
		if (step < 0 || step >= TRACK_LENGTH) {
			return null;
		}
		return (color.startIndex() + step) % TRACK_LENGTH;
	}

	private static GameState transitionTurn(GameState state, String playerId, String message) {
		String next = nextPlayer(state.players(), playerId);
		return copy(state, state.tokens(), next, GamePhase.ROLL, null, List.of(),
				0, state.turnNumber() + 1, state.winner(), message);
	}

	private static String nextPlayer(List<PlayerConfig> players, String currentId) {
		for (int index = 0; index < players.size(); index++) {
			if (players.get(index).id().equals(currentId)) {
				return players.get((index + 1) % players.size()).id();
			}
		}
		return players.isEmpty() ? currentId : players.get(0).id();
	}

	private static PlayerConfig findPlayer(List<PlayerConfig> players, String id) {
		return players.stream().filter(player -> player.id().equals(id)).findFirst().orElse(null);
	}

	private static GameState copy(GameState source, List<TokenState> tokens, String currentPlayer,
			GamePhase phase, Integer die, List<LegalMove> legalMoves, int sixes, int turn,
			String winner, String message) {
		return new GameState(source.players(), tokens, currentPlayer, phase, die, legalMoves,
				sixes, turn, winner, message);
	}
}
