package com.ludo.backend.match;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

public final class MatchDtos {
	private MatchDtos() {}
	public record CommandRequest(
			@NotBlank @Pattern(regexp = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}") String commandId,
			@NotBlank String commandType,
			@Positive long stateVersion,
			String payload) {}
	public record MatchResponse(String matchId, long stateVersion, String phase, String state) {}
}
