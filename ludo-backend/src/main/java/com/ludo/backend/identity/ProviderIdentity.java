package com.ludo.backend.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "provider_identities")
public class ProviderIdentity {
	@Id
	@Column(length = 36)
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "account_id")
	private Account account;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private ProviderType provider;

	@Column(name = "provider_subject", length = 255)
	private String providerSubject;

	@Column(name = "device_binding_hash", columnDefinition = "BINARY(32)")
	private byte[] deviceBindingHash;

	@Column(name = "apple_revocation_token_ciphertext", columnDefinition = "VARBINARY(4096)")
	private byte[] appleRevocationTokenCiphertext;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected ProviderIdentity() {}

	public ProviderIdentity(String id, Account account, ProviderType provider, Instant now) {
		this.id = id;
		this.account = account;
		this.provider = provider;
		this.createdAt = now;
	}

	public String getId() { return id; }
	public Account getAccount() { return account; }
	public ProviderType getProvider() { return provider; }
	public String getProviderSubject() { return providerSubject; }
	public void setProviderSubject(String providerSubject) { this.providerSubject = providerSubject; }
	public byte[] getDeviceBindingHash() { return deviceBindingHash; }
	public void setDeviceBindingHash(byte[] deviceBindingHash) { this.deviceBindingHash = deviceBindingHash; }
	public byte[] getAppleRevocationTokenCiphertext() { return appleRevocationTokenCiphertext; }
	public void setAppleRevocationTokenCiphertext(byte[] value) { this.appleRevocationTokenCiphertext = value; }
}
