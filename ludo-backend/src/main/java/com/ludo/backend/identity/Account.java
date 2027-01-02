package com.ludo.backend.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "accounts")
public class Account {
	@Id
	@Column(length = 36)
	private String id;

	@Enumerated(EnumType.STRING)
	@Column(name = "account_kind", nullable = false, length = 16)
	private AccountKind kind;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "deleted_at")
	private Instant deletedAt;

	protected Account() {}

	public Account(String id, AccountKind kind, Instant now) {
		this.id = id;
		this.kind = kind;
		this.createdAt = now;
		this.updatedAt = now;
	}

	public String getId() { return id; }
	public AccountKind getKind() { return kind; }
	public Instant getCreatedAt() { return createdAt; }
	public Instant getUpdatedAt() { return updatedAt; }
	public Instant getDeletedAt() { return deletedAt; }
	public void setKind(AccountKind kind) { this.kind = kind; }
	public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }
}
