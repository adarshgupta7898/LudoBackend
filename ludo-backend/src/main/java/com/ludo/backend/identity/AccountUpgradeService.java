package com.ludo.backend.identity;

import com.ludo.backend.identity.AccountDeletionTransaction.DeletionResult;
import com.ludo.backend.realtime.RealtimeSocketHandler;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AccountUpgradeService {
	private final JdbcTemplate jdbc;
	private final AccountRepository accounts;
	private final ProviderIdentityRepository providers;
	private final ProviderIdentityConcurrency providerIdentityConcurrency;
	private final PlayerProfileRepository profiles;
	private final GuestAccountService guests;
	private final AccountDeletionTransaction deletion;
	private final AppleRevocationService appleRevocation;
	private final RealtimeSocketHandler realtime;
	private final SecureRandom random = new SecureRandom();
	private final int confirmationTtlSeconds;

	public AccountUpgradeService(
			JdbcTemplate jdbc,
			AccountRepository accounts,
			ProviderIdentityRepository providers,
			ProviderIdentityConcurrency providerIdentityConcurrency,
			PlayerProfileRepository profiles,
			GuestAccountService guests,
			AccountDeletionTransaction deletion,
			AppleRevocationService appleRevocation,
			RealtimeSocketHandler realtime,
			@Value("${ACCOUNT_SWITCH_CONFIRMATION_TTL_SECONDS:300}") int confirmationTtlSeconds) {
		this.jdbc = jdbc;
		this.accounts = accounts;
		this.providers = providers;
		this.providerIdentityConcurrency = providerIdentityConcurrency;
		this.profiles = profiles;
		this.guests = guests;
		this.deletion = deletion;
		this.appleRevocation = appleRevocation;
		this.realtime = realtime;
		this.confirmationTtlSeconds = confirmationTtlSeconds;
		if (confirmationTtlSeconds < 1 || confirmationTtlSeconds > 600) {
			throw new IllegalStateException("Account switch confirmation TTL must be between 1 and 600 seconds.");
		}
	}

	public UpgradeOutcome upgrade(
			String guestAccountId,
			String guestSessionId,
			ProviderType provider,
			String subject,
			byte[] appleRevocationTokenCiphertext) {
		if (provider == null || provider == ProviderType.GUEST || subject == null || subject.isBlank()) {
			throw new AccountLifecycleException(
					HttpStatus.UNAUTHORIZED, "PROVIDER_IDENTITY_INVALID", "Provider identity could not be verified.");
		}
		return providerIdentityConcurrency.execute(
				provider,
				subject,
				() -> upgradeInTransaction(
						guestAccountId, guestSessionId, provider, subject, appleRevocationTokenCiphertext));
	}

	private UpgradeOutcome upgradeInTransaction(
			String guestAccountId,
			String guestSessionId,
			ProviderType provider,
			String subject,
			byte[] appleRevocationTokenCiphertext) {
		AccountRow current = lockAccountAndSession(guestAccountId, guestSessionId, true);
		Account account = accounts.findById(guestAccountId).orElseThrow();
		ProviderIdentity identity = providers.findByProviderAndProviderSubject(provider, subject).orElse(null);
		if (identity == null) {
			if (!"GUEST".equals(current.kind())) {
				throw new AccountLifecycleException(
						HttpStatus.CONFLICT, "GUEST_ACCOUNT_REQUIRED", "This operation requires an active guest account.");
			}
			if (provider == ProviderType.APPLE && appleRevocationTokenCiphertext == null) {
				throw new IllegalStateException("Apple did not provide a revocable token");
			}
			identity = new ProviderIdentity(UUID.randomUUID().toString(), account, provider, Instant.now());
			identity.setProviderSubject(subject);
			identity.setAppleRevocationTokenCiphertext(appleRevocationTokenCiphertext);
			providers.saveAndFlush(identity);
			return upgraded(account, provider);
		}

		String ownerId = identity.getAccount().getId();
		if (ownerId.equals(guestAccountId)) {
			if (provider == ProviderType.APPLE && appleRevocationTokenCiphertext != null) {
				identity.setAppleRevocationTokenCiphertext(appleRevocationTokenCiphertext);
			}
			return upgraded(account, provider);
		}
		if (!"GUEST".equals(current.kind())) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "GUEST_ACCOUNT_REQUIRED", "This operation requires an active guest account.");
		}

		AccountRow target = lockAccount(ownerId);
		if (target == null || target.deleted() || !"REGISTERED".equals(target.kind())) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "PROVIDER_ACCOUNT_UNAVAILABLE", "The provider account cannot be used.");
		}
		if (hasActiveRoomOrMatch(guestAccountId)) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT,
					"ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME",
					"Leave the current room or match before switching accounts.");
		}
		jdbc.update(
				"UPDATE account_switch_requests SET status = 'EXPIRED' "
						+ "WHERE guest_account_id = ? AND status = 'OPEN' "
						+ "AND expires_at <= CURRENT_TIMESTAMP(6)",
				guestAccountId);
		Integer pending = jdbc.queryForObject(
				"SELECT COUNT(*) FROM account_switch_requests WHERE guest_account_id = ? "
						+ "AND status = 'OPEN' AND expires_at > CURRENT_TIMESTAMP(6)",
				Integer.class,
				guestAccountId);
		if (pending != null && pending > 0) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "SWITCH_ALREADY_PENDING", "Cancel the pending account switch first.");
		}
		String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
		byte[] tokenHash = sha256(rawToken);
		jdbc.update(
				"INSERT INTO account_switch_requests "
						+ "(id, confirmation_token_hash, guest_account_id, guest_session_id, target_account_id, "
						+ "provider, provider_subject_hash, expires_at) "
						+ "VALUES (?, ?, ?, ?, ?, ?, ?, TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)))",
				UUID.randomUUID().toString(),
				tokenHash,
				guestAccountId,
				guestSessionId,
				ownerId,
				provider.name(),
				sha256(subject),
				confirmationTtlSeconds);
		Instant expiresAt = jdbc.queryForObject(
				"SELECT expires_at FROM account_switch_requests WHERE confirmation_token_hash = ?",
				(result, row) -> result.getTimestamp(1).toInstant(),
				tokenHash);
		return new SwitchConfirmationRequired(rawToken, expiresAt);
	}

	@Transactional
	public CompletionOutcome confirm(
			String guestAccountId,
			String guestSessionId,
			String confirmationToken,
			ProviderType proofProvider,
			String proofSubject,
			byte[] appleRevocationTokenCiphertext,
			boolean confirmed) {
		if (!confirmed) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "SWITCH_CONFIRMATION_REQUIRED", "Explicit confirmation is required.");
		}
		if (confirmationToken == null || confirmationToken.isBlank()) {
			throw invalidSwitchToken();
		}
		byte[] tokenHash = sha256(confirmationToken);
		String requestGuestId = jdbc.query(
				"SELECT guest_account_id FROM account_switch_requests WHERE confirmation_token_hash = ?",
				result -> result.next() ? result.getString(1) : null,
				tokenHash);
		if (requestGuestId == null || !requestGuestId.equals(guestAccountId)) {
			throw invalidSwitchToken();
		}
		lockAccountAndSession(guestAccountId, guestSessionId, false);
		SwitchRequest request = jdbc.query(
				"SELECT guest_session_id, target_account_id, provider, provider_subject_hash, status, "
						+ "expires_at <= CURRENT_TIMESTAMP(6) AS expired "
						+ "FROM account_switch_requests WHERE confirmation_token_hash = ? FOR UPDATE",
				result -> result.next()
						? new SwitchRequest(
								result.getString("guest_session_id"),
								result.getString("target_account_id"),
								ProviderType.valueOf(result.getString("provider")),
								result.getBytes("provider_subject_hash"),
								result.getString("status"),
								result.getBoolean("expired"))
						: null,
				tokenHash);
		if (request == null
				|| !request.guestSessionId().equals(guestSessionId)
				|| !"OPEN".equals(request.status())) {
			throw invalidSwitchToken();
		}
		if (request.expired()) {
			jdbc.update(
					"UPDATE account_switch_requests SET status = 'EXPIRED' "
							+ "WHERE confirmation_token_hash = ? AND status = 'OPEN'",
					tokenHash);
			return new ConfirmationExpired();
		}
		if (proofProvider != request.provider()
				|| proofSubject == null
				|| !MessageDigest.isEqual(request.providerSubjectHash(), sha256(proofSubject))) {
			throw new AccountLifecycleException(
					HttpStatus.UNAUTHORIZED, "SWITCH_IDENTITY_MISMATCH", "Provider identity could not be verified.");
		}
		if (hasActiveRoomOrMatch(guestAccountId)) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT,
					"ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME",
					"Leave the current room or match before switching accounts.");
		}
		AccountRow target = lockAccount(request.targetAccountId());
		if (target == null || target.deleted() || !"REGISTERED".equals(target.kind())) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "PROVIDER_ACCOUNT_UNAVAILABLE", "The provider account cannot be used.");
		}
		String identityOwner = jdbc.query(
				"SELECT account_id FROM provider_identities "
						+ "WHERE provider = ? AND provider_subject = ? FOR UPDATE",
				result -> result.next() ? result.getString(1) : null,
				request.provider().name(),
				proofSubject);
		if (!request.targetAccountId().equals(identityOwner)) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "PROVIDER_ACCOUNT_UNAVAILABLE", "The provider account cannot be used.");
		}

		GuestDtos.SessionResponse targetSession = guests.createProviderSessionWithLockedIdentity(
				request.provider(), proofSubject, appleRevocationTokenCiphertext);
		List<byte[]> oldAppleTokens = jdbc.query(
				"SELECT apple_revocation_token_ciphertext FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'APPLE' FOR UPDATE",
				(result, row) -> result.getBytes(1),
				guestAccountId);
		AppleRevocationService.Attempt revocation = oldAppleTokens.isEmpty()
				? null : appleRevocation.revoke(oldAppleTokens.get(0));
		jdbc.update(
				"UPDATE account_switch_requests SET status = 'CONFIRMED', completed_at = CURRENT_TIMESTAMP(6) "
						+ "WHERE confirmation_token_hash = ? AND status = 'OPEN'",
				tokenHash);
		DeletionResult result = deletion.delete(guestAccountId, null, revocation);
		if (!result.deleted()) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "ACCOUNT_SWITCH_FAILED", "The account switch could not be completed.");
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				realtime.closeAccountConnections(guestAccountId);
			}
		});
		return new SwitchCompleted(targetSession);
	}

	@Transactional
	public void cancel(String guestAccountId, String guestSessionId) {
		lockAccountAndSession(guestAccountId, guestSessionId, false);
		jdbc.update(
				"UPDATE account_switch_requests SET status = 'CANCELLED', completed_at = CURRENT_TIMESTAMP(6) "
						+ "WHERE guest_account_id = ? AND status = 'OPEN' "
						+ "AND expires_at > CURRENT_TIMESTAMP(6)",
				guestAccountId);
		jdbc.update(
				"UPDATE account_switch_requests SET status = 'EXPIRED', completed_at = CURRENT_TIMESTAMP(6) "
						+ "WHERE guest_account_id = ? AND status = 'OPEN' "
						+ "AND expires_at <= CURRENT_TIMESTAMP(6)",
				guestAccountId);
	}

	private UpgradeResponse upgraded(Account account, ProviderType provider) {
		if (account.getKind() == AccountKind.GUEST) {
			account.setKind(AccountKind.REGISTERED);
			accounts.save(account);
			// Finding 1 fix: remove the GUEST device binding so the old deviceId can no
			// longer resume this account through POST /api/v1/auth/guest. The defence-in-
			// depth kind-check in GuestAccountService.createOrResumeInTransaction remains
			// as a secondary guard.
			jdbc.update("DELETE FROM provider_identities WHERE account_id = ? AND provider = 'GUEST'",
					account.getId());
		}
		PlayerProfile profile = profiles.findById(account.getId()).orElseThrow();
		return new UpgradeResponse(account.getId(), profile.getAccountId(), profile.getDisplayName(), provider);
	}

	private AccountRow lockAccountAndSession(String accountId, String sessionId, boolean allowRegistered) {
		AccountRow account = lockAccount(accountId);
		if (account == null || account.deleted()) {
			throw new AccountLifecycleException(
					HttpStatus.UNAUTHORIZED, "GUEST_SESSION_INVALID", "The guest session is no longer active.");
		}
		if (!"GUEST".equals(account.kind()) && !(allowRegistered && "REGISTERED".equals(account.kind()))) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "GUEST_ACCOUNT_REQUIRED", "This operation requires an active guest account.");
		}
		String sessionAccount = jdbc.query(
				"SELECT account_id FROM auth_sessions WHERE id = ? AND revoked_at IS NULL FOR UPDATE",
				result -> result.next() ? result.getString(1) : null,
				sessionId);
		if (!accountId.equals(sessionAccount)) {
			throw new AccountLifecycleException(
					HttpStatus.UNAUTHORIZED, "GUEST_SESSION_INVALID", "The guest session is no longer active.");
		}
		return account;
	}

	private AccountRow lockAccount(String accountId) {
		return jdbc.query(
				"SELECT account_kind, deleted_at IS NOT NULL AS deleted "
						+ "FROM accounts WHERE id = ? FOR UPDATE",
				result -> result.next()
						? new AccountRow(result.getString("account_kind"), result.getBoolean("deleted"))
						: null,
				accountId);
	}

	private boolean hasActiveRoomOrMatch(String accountId) {
		Integer active = jdbc.queryForObject(
				"SELECT (EXISTS (SELECT 1 FROM room_members rm JOIN rooms r ON r.id = rm.room_id "
						+ "WHERE rm.account_id = ? AND rm.left_at IS NULL AND r.status <> 'CLOSED') "
						+ "OR EXISTS (SELECT 1 FROM match_participants mp JOIN matches m ON m.id = mp.match_id "
						+ "WHERE mp.account_id = ? AND mp.original_human = TRUE AND m.phase IN ('ROLL', 'MOVE')))",
				Integer.class,
				accountId,
				accountId);
		return active != null && active != 0;
	}

	private AccountLifecycleException invalidSwitchToken() {
		return new AccountLifecycleException(
				HttpStatus.CONFLICT, "SWITCH_TOKEN_INVALID", "The account switch confirmation is invalid or used.");
	}

	private byte[] randomBytes(int length) {
		byte[] bytes = new byte[length];
		random.nextBytes(bytes);
		return bytes;
	}

	private byte[] sha256(String value) {
		return sha256(value.getBytes(StandardCharsets.UTF_8));
	}

	private byte[] sha256(byte[] value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value);
		} catch (Exception exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	public sealed interface UpgradeOutcome permits UpgradeResponse, SwitchConfirmationRequired {}

	public record UpgradeResponse(
			String accountId,
			String profileId,
			String displayName,
			ProviderType provider) implements UpgradeOutcome {}

	public record SwitchConfirmationRequired(
			String confirmationToken,
			Instant expiresAt) implements UpgradeOutcome {}

	public sealed interface CompletionOutcome permits SwitchCompleted, ConfirmationExpired {}

	public record SwitchCompleted(GuestDtos.SessionResponse session) implements CompletionOutcome {}

	public record ConfirmationExpired() implements CompletionOutcome {}

	private record AccountRow(String kind, boolean deleted) {}

	private record SwitchRequest(
			String guestSessionId,
			String targetAccountId,
			ProviderType provider,
			byte[] providerSubjectHash,
			String status,
			boolean expired) {}
}
