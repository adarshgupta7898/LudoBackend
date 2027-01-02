package com.ludo.backend.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ludo.backend.match.MatchService;
import com.ludo.backend.realtime.RealtimeSocketHandler;

@Service
public class AccountDeletionService {
	private final JdbcTemplate jdbc;
	private final AccountDeletionTransaction deletion;
	private final AppleRevocationService appleRevocation;
	private final MatchService matches;
	private final RealtimeSocketHandler realtime;
	private final String codeTtlSeconds;

	public AccountDeletionService(
			JdbcTemplate jdbc,
			AccountDeletionTransaction deletion,
			AppleRevocationService appleRevocation,
			MatchService matches,
			RealtimeSocketHandler realtime,
			@Value("${ludo.account-deletion.code-ttl-seconds:}") String codeTtlSeconds) {
		this.jdbc = jdbc;
		this.deletion = deletion;
		this.appleRevocation = appleRevocation;
		this.matches = matches;
		this.realtime = realtime;
		this.codeTtlSeconds = codeTtlSeconds;
	}

	@Transactional
	public void registerGuestVerificationCode(String accountId, String code) {
		if (code == null || code.length() < 32 || code.length() > 128) {
			throw new IllegalArgumentException("Verification code format is invalid");
		}
		int ttl;
		try {
			ttl = Integer.parseInt(codeTtlSeconds);
		} catch (NumberFormatException exception) {
			throw new AccountDeletionUnavailableException("Guest deletion is not configured");
		}
		if (ttl < 1) {
			throw new AccountDeletionUnavailableException("Guest deletion is not configured");
		}
		String kind = jdbc.query(
				"SELECT account_kind FROM accounts WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
				result -> result.next() ? result.getString(1) : null, accountId);
		if (!"GUEST".equals(kind)) {
			throw new IllegalArgumentException("Guest account was not found");
		}
		byte[] codeHash = sha256(code);
		jdbc.update("DELETE FROM account_deletion_codes WHERE account_id = ? AND consumed_at IS NULL",
				accountId);
		jdbc.update("INSERT INTO account_deletion_codes "
						+ "(id, account_id, verification_code_hash, expires_at) "
						+ "VALUES (?, ?, ?, TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)))",
				UUID.randomUUID().toString(), accountId, codeHash, ttl);
	}

	public void deleteAuthenticatedAccount(String accountId) {
		AppleToken token = appleTokenFor(accountId);
		AppleRevocationService.Attempt attempt = token.linked()
				? appleRevocation.revoke(token.ciphertext()) : null;
		AccountDeletionTransaction.DeletionResult result = deletion.delete(accountId, null, attempt);
		publishDeletion(accountId, result);
	}

	public boolean deleteGuestByVerificationCode(String code) {
		if (code == null || code.length() < 32 || code.length() > 128) {
			return false;
		}
		byte[] codeHash = sha256(code);
		String accountId = jdbc.query(
				"SELECT account_id FROM account_deletion_codes WHERE verification_code_hash = ? "
						+ "AND consumed_at IS NULL AND expires_at > CURRENT_TIMESTAMP(6)",
				result -> result.next() ? result.getString(1) : null, codeHash);
		if (accountId == null) {
			return false;
		}
		AppleToken token = appleTokenFor(accountId);
		AppleRevocationService.Attempt attempt = token.linked()
				? appleRevocation.revoke(token.ciphertext()) : null;
		AccountDeletionTransaction.DeletionResult result = deletion.delete(accountId, codeHash, attempt);
		publishDeletion(accountId, result);
		return result.deleted();
	}

	private AppleToken appleTokenFor(String accountId) {
		List<byte[]> tokens = jdbc.query(
				"SELECT apple_revocation_token_ciphertext FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'APPLE'",
				(result, row) -> result.getBytes(1), accountId);
		return tokens.isEmpty() ? new AppleToken(false, null) : new AppleToken(true, tokens.get(0));
	}

	private void publishDeletion(String accountId, AccountDeletionTransaction.DeletionResult result) {
		if (!result.deleted()) {
			return;
		}
		realtime.closeAccountConnections(accountId);
		for (String roomId : result.changedRoomIds()) {
			realtime.broadcastClosedRoomSnapshot(roomId, null, 0);
			var snapshot = matches.latestSnapshotForRoom(roomId);
			if (snapshot != null) {
				realtime.broadcastMatchSnapshot(roomId, snapshot);
			}
		}
	}

	private byte[] sha256(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		} catch (Exception exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private record AppleToken(boolean linked, byte[] ciphertext) {}

	public static final class AccountDeletionUnavailableException extends IllegalStateException {
		public AccountDeletionUnavailableException(String message) {
			super(message);
		}
	}
}
