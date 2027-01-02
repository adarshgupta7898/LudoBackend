package com.ludo.backend.match;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@IdClass(MatchCommandId.class)
@Table(name = "match_commands")
public class MatchCommand {
	@Id
	@Column(name = "match_id", length = 36)
	private String matchId;
	@Id
	@Column(name = "command_id", length = 36)
	private String commandId;
	@Column(name = "account_id", nullable = false, length = 36)
	private String accountId;
	@Column(name = "command_type", nullable = false, length = 32)
	private String commandType;
	@Column(name = "state_version", nullable = false)
	private long stateVersion;
	@Column(name = "response_state_json", nullable = false, columnDefinition = "JSON")
	private String responseStateJson;
	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected MatchCommand() {}

	public MatchCommand(String matchId, String commandId, String accountId, String commandType,
			long stateVersion, String responseStateJson, Instant now) {
		this.matchId = matchId;
		this.commandId = commandId;
		this.accountId = accountId;
		this.commandType = commandType;
		this.stateVersion = stateVersion;
		this.responseStateJson = responseStateJson;
		this.createdAt = now;
	}

	public String getResponseStateJson() { return responseStateJson; }
	public String getAccountId() { return accountId; }
	public long getStateVersion() { return stateVersion; }
}
