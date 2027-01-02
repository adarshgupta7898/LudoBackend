package com.ludo.backend.rooms;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "rooms")
public class Room {
	@Id
	@Column(length = 36)
	private String id;
	@Column(nullable = false, length = 6)
	private String code;
	@Column(name = "invitation_token_hash", nullable = false, columnDefinition = "BINARY(32)")
	private byte[] invitationTokenHash;
	@Column(name = "creator_account_id", nullable = false, length = 36)
	private String creatorAccountId;
	@Column(nullable = false, length = 16)
	private String status;
	@Column(name = "created_at", nullable = false)
	private Instant createdAt;
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;
	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	protected Room() {}

	public Room(String id, String code, byte[] invitationTokenHash, String creatorAccountId, Instant now) {
		this.id = id;
		this.code = code;
		this.invitationTokenHash = invitationTokenHash;
		this.creatorAccountId = creatorAccountId;
		this.status = "LOBBY";
		this.createdAt = now;
		this.updatedAt = now;
		this.expiresAt = now.plusSeconds(15 * 60);
	}

	public String getId() { return id; }
	public String getCode() { return code; }
	public byte[] getInvitationTokenHash() { return invitationTokenHash; }
	public String getCreatorAccountId() { return creatorAccountId; }
	public void setCreatorAccountId(String creatorAccountId) { this.creatorAccountId = creatorAccountId; }
	public String getStatus() { return status; }
	public void setStatus(String status) { this.status = status; }
	public Instant getExpiresAt() { return expiresAt; }
	public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
	public void touch(Instant now) { this.updatedAt = now; }
}
