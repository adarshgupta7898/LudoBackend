package com.ludo.backend.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "player_profiles")
public class PlayerProfile {
	@Id
	@Column(name = "account_id", length = 36)
	private String accountId;

	@OneToOne
	@MapsId
	@JoinColumn(name = "account_id")
	private Account account;

	@Column(name = "display_name", nullable = false, length = 20)
	private String displayName;

	@Column(name = "avatar_code", nullable = false, length = 64)
	private String avatarCode;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	protected PlayerProfile() {}

	public PlayerProfile(Account account, String displayName, String avatarCode, Instant now) {
		this.account = account;
		this.displayName = displayName;
		this.avatarCode = avatarCode;
		this.createdAt = now;
		this.updatedAt = now;
	}

	public String getAccountId() { return accountId; }
	public String getDisplayName() { return displayName; }
	public void setDisplayName(String displayName) { this.displayName = displayName; }
	public String getAvatarCode() { return avatarCode; }
	public void setAvatarCode(String avatarCode) { this.avatarCode = avatarCode; }
	public Instant getUpdatedAt() { return updatedAt; }
	public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
