package com.ludo.backend.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@IdClass(RefreshRotationId.class)
@Table(name = "auth_refresh_rotations")
public class RefreshRotation {
	@Id
	@Column(name = "session_id", length = 36)
	private String sessionId;

	@Id
	@Column(name = "old_token_hash", nullable = false, columnDefinition = "BINARY(32)")
	private byte[] oldTokenHash;

	@Column(name = "request_id", nullable = false, length = 36)
	private String requestId;

	@Column(name = "replacement_token_hash", nullable = false, columnDefinition = "BINARY(32)")
	private byte[] replacementTokenHash;

	@Column(name = "response_ciphertext", nullable = false, columnDefinition = "VARBINARY(8192)")
	private byte[] responseCiphertext;

	@Column(name = "replacement_first_used_at")
	private Instant replacementFirstUsedAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected RefreshRotation() {}

	public RefreshRotation(String sessionId, byte[] oldTokenHash, String requestId,
			byte[] replacementTokenHash, byte[] responseCiphertext, Instant now) {
		this.sessionId = sessionId;
		this.oldTokenHash = oldTokenHash;
		this.requestId = requestId;
		this.replacementTokenHash = replacementTokenHash;
		this.responseCiphertext = responseCiphertext;
		this.createdAt = now;
	}

	public String getSessionId() { return sessionId; }
	public String getRequestId() { return requestId; }
	public byte[] getReplacementTokenHash() { return replacementTokenHash; }
	public byte[] getResponseCiphertext() { return responseCiphertext; }
	public Instant getReplacementFirstUsedAt() { return replacementFirstUsedAt; }
	public void markReplacementUsed(Instant now) { this.replacementFirstUsedAt = now; }
}
