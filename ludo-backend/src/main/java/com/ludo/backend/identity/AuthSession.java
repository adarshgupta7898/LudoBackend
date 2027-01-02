package com.ludo.backend.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "auth_sessions")
public class AuthSession {
	@Id
	@Column(length = 36)
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "account_id")
	private Account account;

	@Column(name = "refresh_token_hash", nullable = false, columnDefinition = "BINARY(32)")
	private byte[] refreshTokenHash;

	@Column(name = "rotated_from_token_hash", columnDefinition = "BINARY(32)")
	private byte[] rotatedFromTokenHash;

	@Column(name = "rotation_request_id", length = 36)
	private String rotationRequestId;

	@Column(name = "rotation_response_ciphertext", columnDefinition = "VARBINARY(8192)")
	private byte[] rotationResponseCiphertext;

	@Column(name = "replacement_first_used_at")
	private Instant replacementFirstUsedAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "last_used_at", nullable = false)
	private Instant lastUsedAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	protected AuthSession() {}

	public AuthSession(String id, Account account, byte[] refreshTokenHash, Instant now) {
		this.id = id;
		this.account = account;
		this.refreshTokenHash = refreshTokenHash;
		this.createdAt = now;
		this.lastUsedAt = now;
	}

	public String getId() { return id; }
	public Account getAccount() { return account; }
	public byte[] getRefreshTokenHash() { return refreshTokenHash; }
	public void setRefreshTokenHash(byte[] refreshTokenHash) { this.refreshTokenHash = refreshTokenHash; }
	public byte[] getRotatedFromTokenHash() { return rotatedFromTokenHash; }
	public void setRotatedFromTokenHash(byte[] rotatedFromTokenHash) { this.rotatedFromTokenHash = rotatedFromTokenHash; }
	public String getRotationRequestId() { return rotationRequestId; }
	public void setRotationRequestId(String rotationRequestId) { this.rotationRequestId = rotationRequestId; }
	public byte[] getRotationResponseCiphertext() { return rotationResponseCiphertext; }
	public void setRotationResponseCiphertext(byte[] value) { this.rotationResponseCiphertext = value; }
	public Instant getReplacementFirstUsedAt() { return replacementFirstUsedAt; }
	public void setReplacementFirstUsedAt(Instant value) { this.replacementFirstUsedAt = value; }
	public Instant getRevokedAt() { return revokedAt; }
	public void revoke(Instant now) { this.revokedAt = now; }
	public void markUsed(Instant now) { this.lastUsedAt = now; }
}
