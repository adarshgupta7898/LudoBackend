package com.ludo.backend.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LudoEngineTest {

	private final List<PlayerConfig> players = List.of(
			new PlayerConfig("red", BoardColor.RED, PlayerType.HUMAN, "Red"),
			new PlayerConfig("blue", BoardColor.BLUE, PlayerType.HUMAN, "Blue"));

	@Test
	void sixEntersYardTokenAtStartAndGrantsAnotherRoll() {
		GameState initial = LudoEngine.createGame(players, "red");

		GameState afterRoll = LudoEngine.roll(initial, 6);

		assertEquals(GamePhase.MOVE, afterRoll.phase());
		assertEquals(4, afterRoll.legalMoves().size());
		MoveResult result = LudoEngine.applyMove(afterRoll, "red-0");
		assertTrue(result.accepted());
		assertEquals(0, token(result.state(), "red-0").step());
		assertEquals("red", result.state().currentPlayer());
		assertEquals(1, result.state().turnNumber());
	}

	@Test
	void thirdConsecutiveSixForfeitsTurnAndResetsCounter() {
		GameState state = stateWith(List.of(), GamePhase.ROLL, null, 2, 4, "red", null);

		GameState next = LudoEngine.roll(state, 6);

		assertEquals(GamePhase.ROLL, next.phase());
		assertEquals("blue", next.currentPlayer());
		assertEquals(0, next.consecutiveSixes());
		assertEquals(5, next.turnNumber());
		assertNull(next.diceValue());
	}

	@Test
	void sixWithNoLegalMoveKeepsTurnButNonSixPassesIt() {
		GameState blockedOnSix = stateWith(
				tokensAt("red-0", 56, "red-1", 56, "red-2", 56, "red-3", 56),
				GamePhase.ROLL, null, 0, 1, "red", null);

		GameState six = LudoEngine.roll(blockedOnSix, 6);
		assertEquals(GamePhase.ROLL, six.phase());
		assertEquals("red", six.currentPlayer());
		assertEquals(6, six.diceValue());
		assertEquals(1, six.consecutiveSixes());

		GameState blockedOnTwo = stateWith(
				tokensAt("red-0", 56, "red-1", 56, "red-2", 56, "red-3", 56),
				GamePhase.ROLL, null, 1, 1, "red", null);
		GameState two = LudoEngine.roll(blockedOnTwo, 2);
		assertEquals("blue", two.currentPlayer());
		assertEquals(0, two.consecutiveSixes());
	}

	@Test
	void capturesSingleOpponentButNotProtectedStack() {
		GameState oneOpponent = stateWith(tokensAt("red-0", 0, "blue-0", 40), GamePhase.ROLL, null, 0, 1, "red", null);
		GameState captureMove = LudoEngine.roll(oneOpponent, 1);
		MoveResult capture = LudoEngine.applyMove(captureMove, "red-0");

		assertTrue(capture.accepted());
		assertEquals(-1, token(capture.state(), "blue-0").step());
		assertEquals("red", capture.state().currentPlayer());

		GameState protectedStack = stateWith(
				tokensAt("red-0", 0, "blue-0", 40, "blue-1", 40),
				GamePhase.ROLL, null, 0, 1, "red", null);
		GameState legal = LudoEngine.roll(protectedStack, 1);

		assertTrue(legal.legalMoves().get(0).capturedTokenIds().isEmpty());
	}

	@Test
	void safeSquareCannotCapture() {
		GameState state = stateWith(tokensAt("red-0", -1, "blue-0", 39), GamePhase.ROLL, null, 0, 1, "red", null);

		GameState afterRoll = LudoEngine.roll(state, 6);
		MoveResult result = LudoEngine.applyMove(afterRoll, "red-0");

		assertTrue(result.accepted());
		assertEquals(39, token(result.state(), "blue-0").step());
		assertTrue(afterRoll.legalMoves().get(0).capturedTokenIds().isEmpty());
	}

	@Test
	void staleTimeoutDoesNotChangeState() {
		GameState state = LudoEngine.createGame(players, "red");

		GameState stale = LudoEngine.passTurn(state, "blue", state.turnNumber(), "timeout");

		assertSame(state, stale);
		assertEquals(state, stale);
		GameState current = LudoEngine.passTurn(state, "red", state.turnNumber(), "timeout");
		assertEquals("blue", current.currentPlayer());
		assertEquals(2, current.turnNumber());
	}

	@Test
	void finalStepRequiresExactRollAndCompletingAllTokensWins() {
		GameState nearFinish = stateWith(tokensAt("red-0", 56), GamePhase.ROLL, null, 0, 1, "red", null);
		assertEquals("blue", LudoEngine.roll(nearFinish, 2).currentPlayer());

		List<TokenState> finishedTokens = new ArrayList<>();
		for (int index = 0; index < 3; index++) {
			finishedTokens.add(new TokenState("red-" + index, "red", BoardColor.RED, 57));
		}
		finishedTokens.add(new TokenState("red-3", "red", BoardColor.RED, 56));
		for (int index = 0; index < 4; index++) {
			finishedTokens.add(new TokenState("blue-" + index, "blue", BoardColor.BLUE, -1));
		}
		GameState finalMove = stateWith(finishedTokens, GamePhase.ROLL, null, 0, 1, "red", null);

		MoveResult result = LudoEngine.applyMove(LudoEngine.roll(finalMove, 1), "red-3");

		assertTrue(result.accepted());
		assertEquals(GamePhase.GAME_OVER, result.state().phase());
		assertEquals("red", result.state().winner());
	}

	@Test
	void normalBotTakesCaptureAndKeepsStableTokenOrderForTies() {
		GameState captureChoice = stateWith(tokensAt("red-0", 0, "red-1", 5, "blue-0", 40),
				GamePhase.ROLL, null, 0, 1, "red", null);
		GameState moveChoice = LudoEngine.roll(captureChoice, 1);

		assertEquals("red-0", NormalBot.chooseNormalMove(moveChoice).orElseThrow().tokenId());

		GameState tie = stateWith(tokensAt("red-0", 4, "red-1", 4), GamePhase.ROLL, null, 0, 1, "red", null);
		GameState tieMove = LudoEngine.roll(tie, 2);

		assertEquals("red-0", NormalBot.chooseNormalMove(tieMove).orElseThrow().tokenId());
		assertTrue(NormalBot.chooseNormalMove(LudoEngine.createGame(players, "red")).isEmpty());
		assertFalse(NormalBot.chooseNormalMove(moveChoice).orElseThrow().capturedTokenIds().isEmpty());
	}

	@Test
	void rejectedAndRepeatedMovesLeaveStateUnchanged() {
		GameState moving = LudoEngine.roll(LudoEngine.createGame(players, "red"), 6);

		MoveResult wrongToken = LudoEngine.applyMove(moving, "blue-0");
		assertFalse(wrongToken.accepted());
		assertSame(moving, wrongToken.state());

		MoveResult accepted = LudoEngine.applyMove(moving, "red-0");
		MoveResult repeated = LudoEngine.applyMove(accepted.state(), "red-0");
		assertTrue(accepted.accepted());
		assertFalse(repeated.accepted());
		assertSame(accepted.state(), repeated.state());
	}

	private GameState stateWith(List<TokenState> tokens, GamePhase phase, Integer die, int sixes,
			int turn, String currentPlayer, String winner) {
		List<TokenState> allTokens = new ArrayList<>(tokens);
		for (PlayerConfig player : players) {
			for (int index = 0; index < 4; index++) {
				String id = player.id() + "-" + index;
				if (allTokens.stream().noneMatch(token -> token.id().equals(id))) {
					allTokens.add(new TokenState(id, player.id(), player.color(), -1));
				}
			}
		}
		return new GameState(players, allTokens, currentPlayer, phase, die, List.of(), sixes, turn, winner, "");
	}

	private List<TokenState> tokensAt(Object... idAndStep) {
		List<TokenState> tokens = new ArrayList<>();
		for (int index = 0; index < idAndStep.length; index += 2) {
			String id = (String) idAndStep[index];
			int step = (int) idAndStep[index + 1];
			String owner = id.substring(0, id.lastIndexOf('-'));
			PlayerConfig player = players.stream().filter(candidate -> candidate.id().equals(owner)).findFirst().orElseThrow();
			tokens.add(new TokenState(id, owner, player.color(), step));
		}
		return tokens;
	}

	private TokenState token(GameState state, String id) {
		return state.tokens().stream().filter(token -> token.id().equals(id)).findFirst().orElseThrow();
	}
}
