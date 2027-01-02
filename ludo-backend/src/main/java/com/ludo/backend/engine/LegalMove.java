package com.ludo.backend.engine;

import java.util.List;
import java.util.Objects;

public record LegalMove(
		String tokenId,
		int fromStep,
		int toStep,
		Integer destinationTrackIndex,
		List<String> capturedTokenIds,
		boolean finishesToken) {
	public LegalMove {
		Objects.requireNonNull(tokenId, "tokenId");
		capturedTokenIds = List.copyOf(capturedTokenIds);
	}
}
