package com.ludo.backend.engine;

import java.util.Optional;

public final class NormalBot {
	private static final int PROGRESS = 2;
	private static final int CAPTURE = 45;
	private static final int SAFE_SQUARE = 18;
	private static final int ESCAPE_THREAT = 28;
	private static final int DEPLOY = 14;
	private static final int HOME_LANE = 18;
	private static final int FINISH = 10_000;
	private static final int EXPOSED = 10;
	private static final int SPREAD = 8;

	private NormalBot() {
	}

	public static Optional<LegalMove> chooseNormalMove(GameState state) {
		if (state.phase() != GamePhase.MOVE || state.legalMoves().isEmpty()) {
			return Optional.empty();
		}
		LegalMove bestMove = null;
		int bestScore = Integer.MIN_VALUE;
		for (LegalMove move : state.legalMoves()) {
			int score = score(state, move);
			if (score > bestScore) {
				bestScore = score;
				bestMove = move;
			}
		}
		return Optional.ofNullable(bestMove);
	}

	private static int score(GameState state, LegalMove move) {
		TokenState token = state.tokens().stream()
				.filter(candidate -> candidate.id().equals(move.tokenId()))
				.findFirst()
				.orElse(null);
		if (token == null) {
			return Integer.MIN_VALUE;
		}

		int score = (move.fromStep() < 0 ? 0 : move.toStep() - move.fromStep()) * PROGRESS;
		score += move.capturedTokenIds().size() * CAPTURE;
		if (move.finishesToken()) {
			score += FINISH;
		}
		if (move.fromStep() < 0) {
			score += DEPLOY;
			long inPlay = state.tokens().stream()
					.filter(candidate -> candidate.owner().equals(token.owner()))
					.filter(candidate -> candidate.step() >= 0 && candidate.step() < LudoEngine.FINAL_STEP)
					.count();
			score += SPREAD * (int) Math.max(0, 3 - inPlay);
		}
		if (move.toStep() >= LudoEngine.TRACK_LENGTH && move.toStep() < LudoEngine.FINAL_STEP) {
			score += HOME_LANE;
		}

		if (move.destinationTrackIndex() != null) {
			int destination = move.destinationTrackIndex();
			if (LudoEngine.SAFE_TRACK_INDICES.contains(destination)) {
				score += SAFE_SQUARE;
			}
			Integer oldIndex = LudoEngine.trackIndexForStep(token.color(), token.step());
			if (oldIndex != null
					&& isThreatened(state, token.owner(), oldIndex)
					&& !isThreatened(state, token.owner(), destination)) {
				score += ESCAPE_THREAT;
			}
			if (isThreatened(state, token.owner(), destination)) {
				score -= EXPOSED;
			}
		}
		return score;
	}

	private static boolean isThreatened(GameState state, String owner, int trackIndex) {
		if (LudoEngine.SAFE_TRACK_INDICES.contains(trackIndex)) {
			return false;
		}
		for (TokenState opponent : state.tokens()) {
			if (opponent.owner().equals(owner)) {
				continue;
			}
			Integer opponentIndex = LudoEngine.trackIndexForStep(opponent.color(), opponent.step());
			if (opponentIndex == null) {
				continue;
			}
			int forwardDistance = (trackIndex - opponentIndex + LudoEngine.TRACK_LENGTH)
					% LudoEngine.TRACK_LENGTH;
			int maxSharedAdvance = LudoEngine.TRACK_LENGTH - 1 - opponent.step();
			if (forwardDistance >= 1 && forwardDistance <= LudoEngine.DICE_SIDES
					&& forwardDistance <= maxSharedAdvance) {
				return true;
			}
		}
		return false;
	}
}
