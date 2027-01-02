package com.ludo.backend.match;

import java.io.Serializable;
import java.util.Objects;

public class MatchCommandId implements Serializable {
	private String matchId;
	private String commandId;

	protected MatchCommandId() {}

	public MatchCommandId(String matchId, String commandId) {
		this.matchId = matchId;
		this.commandId = commandId;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof MatchCommandId id
				&& Objects.equals(matchId, id.matchId)
				&& Objects.equals(commandId, id.commandId);
	}

	@Override
	public int hashCode() {
		return Objects.hash(matchId, commandId);
	}
}
