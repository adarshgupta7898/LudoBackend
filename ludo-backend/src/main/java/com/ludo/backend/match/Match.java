package com.ludo.backend.match;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "matches")
public class Match {
	@Id
	@Column(length = 36)
	private String id;
	@Column(name = "room_id", nullable = false, length = 36)
	private String roomId;
	@Column(name = "state_version", nullable = false)
	private long stateVersion;
	@Column(nullable = false, length = 24)
	private String phase;
	@Column(name = "current_player_id", length = 36)
	private String currentPlayerId;
	@Column(name = "turn_deadline_at")
	private Instant turnDeadlineAt;
	@Column(name = "abandonment_deadline_at")
	private Instant abandonmentDeadlineAt;
	@Column(name = "paused_turn_deadline_at")
	private Instant pausedTurnDeadlineAt;
	@Column(name = "game_state_json", nullable = false, columnDefinition = "JSON")
	private String gameStateJson;
	@Column(length = 24)
	private String outcome;
	@Column(name = "started_at", nullable = false)
	private Instant startedAt;
	@Column(name = "ended_at")
	private Instant endedAt;

	protected Match() {}

	public Match(String id, String roomId, String currentPlayerId, String gameStateJson, Instant now) {
		this.id = id;
		this.roomId = roomId;
		this.stateVersion = 1;
		this.phase = "ROLL";
		this.currentPlayerId = currentPlayerId;
		this.turnDeadlineAt = now.plusSeconds(30);
		this.gameStateJson = gameStateJson;
		this.startedAt = now;
	}

	public String getId() { return id; }
	public String getRoomId() { return roomId; }
	public long getStateVersion() { return stateVersion; }
	public void incrementStateVersion() { this.stateVersion++; }
	public String getPhase() { return phase; }
	public String getCurrentPlayerId() { return currentPlayerId; }
	public Instant getTurnDeadlineAt() { return turnDeadlineAt; }
	public Instant getAbandonmentDeadlineAt() { return abandonmentDeadlineAt; }
	public void setPhase(String phase) { this.phase = phase; }
	public String getGameStateJson() { return gameStateJson; }
	public void setGameStateJson(String gameStateJson) { this.gameStateJson = gameStateJson; }
	public Instant getEndedAt() { return endedAt; }
	public String getOutcome() { return outcome; }
	public void setTurnDeadlineAt(Instant turnDeadlineAt) { this.turnDeadlineAt = turnDeadlineAt; }
	public void pauseForAbandonment(Instant now) {
		if (this.abandonmentDeadlineAt == null) {
			this.pausedTurnDeadlineAt = this.turnDeadlineAt;
			this.turnDeadlineAt = null;
			this.abandonmentDeadlineAt = now.plusSeconds(60);
		}
	}
	public void cancelAbandonment(Instant now) {
		if (this.abandonmentDeadlineAt != null) {
			this.abandonmentDeadlineAt = null;
			this.pausedTurnDeadlineAt = null;
			this.turnDeadlineAt = now.plusSeconds(30);
		}
	}
	public void abandon(Instant now) {
		this.phase = "ABANDONED";
		this.turnDeadlineAt = null;
		this.pausedTurnDeadlineAt = null;
		this.abandonmentDeadlineAt = null;
		end("ABANDONED", now);
	}
	public void setCurrentPlayerId(String currentPlayerId) { this.currentPlayerId = currentPlayerId; }
	public void applyState(String currentPlayerId, String phase, String gameStateJson, Instant deadline) {
		this.currentPlayerId = currentPlayerId;
		this.phase = phase;
		this.gameStateJson = gameStateJson;
		this.turnDeadlineAt = deadline;
	}
	public void end(String outcome, Instant endedAt) { this.outcome = outcome; this.endedAt = endedAt; }
}
