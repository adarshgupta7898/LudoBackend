package com.ludo.backend.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GuestAccountService {
	private static final int ACCESS_TOKEN_SECONDS = 900;
	private static final ReentrantLock[] GUEST_CREATION_LOCKS = createGuestCreationLocks();
	private final AccountRepository accounts;
	private final ProviderIdentityRepository providers;
	private final PlayerProfileRepository profiles;
	private final AuthSessionRepository sessions;
	private final RefreshRotationRepository rotations;
	private final JwtService jwtService;
	private final SecretCipher secretCipher;
	private final ObjectMapper objectMapper;
	private final SecureRandom random = new SecureRandom();
	private final Clock clock;
	private final ProviderIdentityConcurrency providerIdentityConcurrency;
	private final TransactionTemplate guestCreationTransaction;

	@Autowired
	public GuestAccountService(
			AccountRepository accounts,
			ProviderIdentityRepository providers,
			PlayerProfileRepository profiles,
			AuthSessionRepository sessions,
			RefreshRotationRepository rotations,
			JwtService jwtService,
			SecretCipher secretCipher,
			ObjectMapper objectMapper,
			PlatformTransactionManager transactionManager,
			ProviderIdentityConcurrency providerIdentityConcurrency) {
		this(accounts, providers, profiles, sessions, rotations, jwtService, secretCipher,
				objectMapper, Clock.systemUTC(), transactionManager, providerIdentityConcurrency);
	}

	GuestAccountService(
			AccountRepository accounts,
			ProviderIdentityRepository providers,
			PlayerProfileRepository profiles,
			AuthSessionRepository sessions,
			RefreshRotationRepository rotations,
			JwtService jwtService,
			SecretCipher secretCipher,
			ObjectMapper objectMapper,
			Clock clock,
			PlatformTransactionManager transactionManager) {
		this(accounts, providers, profiles, sessions, rotations, jwtService, secretCipher,
				objectMapper, clock, transactionManager,
				new ProviderIdentityConcurrency(transactionManager, providers));
	}

	GuestAccountService(
			AccountRepository accounts,
			ProviderIdentityRepository providers,
			PlayerProfileRepository profiles,
			AuthSessionRepository sessions,
			RefreshRotationRepository rotations,
			JwtService jwtService,
			SecretCipher secretCipher,
			ObjectMapper objectMapper,
			Clock clock,
			PlatformTransactionManager transactionManager,
			ProviderIdentityConcurrency providerIdentityConcurrency) {
		this.accounts = accounts;
		this.providers = providers;
		this.profiles = profiles;
		this.sessions = sessions;
		this.rotations = rotations;
		this.jwtService = jwtService;
		this.secretCipher = secretCipher;
		this.objectMapper = objectMapper;
		this.clock = clock;
		this.providerIdentityConcurrency = providerIdentityConcurrency;
		this.guestCreationTransaction = new TransactionTemplate(transactionManager);
		this.guestCreationTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	public GuestDtos.SessionResponse createProviderSession(
			ProviderType provider, String subject, String displayName, byte[] appleRevocationTokenCiphertext) {
		if (provider == ProviderType.GUEST) {
			throw new IllegalArgumentException("GUEST provider is not a web identity");
		}
		if (subject == null || subject.isBlank()) {
			throw new IllegalArgumentException("Provider subject is required");
		}
		// Finding 2 fix: use executeWithCollisionRecovery so that a DB uniqueness
		// constraint violation (possible when two JVM instances race to insert the same
		// provider identity) is handled gracefully: the loser re-reads the winning row
		// and returns the correct existing-account session instead of a raw 409 error.
		return providerIdentityConcurrency.executeWithCollisionRecovery(
				provider,
				subject,
				() -> createProviderSessionInTransaction(
						provider, subject, displayName, appleRevocationTokenCiphertext),
				existingIdentity -> resumeExistingProviderSession(
						existingIdentity, provider, appleRevocationTokenCiphertext));
	}

	private GuestDtos.SessionResponse createProviderSessionInTransaction(
			ProviderType provider, String subject, String displayName, byte[] appleRevocationTokenCiphertext) {
		Instant now = Instant.now(clock);
		ProviderIdentity identity = providers.findByProviderAndProviderSubject(provider, subject).orElse(null);
		Account account;
		PlayerProfile profile;
		if (identity == null) {
			if (provider == ProviderType.APPLE && appleRevocationTokenCiphertext == null) {
				throw new IllegalStateException("Apple did not provide a revocable token");
			}
			account = new Account(UUID.randomUUID().toString(), AccountKind.REGISTERED, now);
			account = accounts.save(account);
			identity = new ProviderIdentity(UUID.randomUUID().toString(), account, provider, now);
			identity.setProviderSubject(subject);
			if (provider == ProviderType.APPLE && appleRevocationTokenCiphertext != null) {
				identity.setAppleRevocationTokenCiphertext(appleRevocationTokenCiphertext);
			}
			providers.save(identity);
			String name = validDisplayName(displayName)
					? displayName.trim()
					: "Player" + (random.nextInt(900000) + 100000);
			profile = new PlayerProfile(account, name, "avatar-01", now);
			profiles.save(profile);
		} else {
			account = identity.getAccount();
			if (account.getDeletedAt() != null) {
				throw new IllegalStateException("Account has been deleted");
			}
			if (provider == ProviderType.APPLE && appleRevocationTokenCiphertext != null) {
				identity.setAppleRevocationTokenCiphertext(appleRevocationTokenCiphertext);
				providers.save(identity);
			}
			profile = profiles.findById(account.getId()).orElseThrow();
		}
		return issueSession(account, profile);
	}

	GuestDtos.SessionResponse createProviderSessionWithLockedIdentity(
			ProviderType provider, String subject, byte[] appleRevocationTokenCiphertext) {
		if (provider == ProviderType.GUEST || subject == null || subject.isBlank()) {
			throw new IllegalArgumentException("Verified provider identity is required");
		}
		return createProviderSessionInTransaction(provider, subject, null, appleRevocationTokenCiphertext);
	}

	/**
	 * Called after a DB uniqueness collision: the transaction that tried to insert
	 * a new identity was rolled back; {@code existingIdentity} is the winning row
	 * re-read in a fresh context. Resume the session for that existing account.
	 * This must not be called with a deleted account; if the account is deleted the
	 * collision is treated as an error.
	 */
	private GuestDtos.SessionResponse resumeExistingProviderSession(
			ProviderIdentity existingIdentity,
			ProviderType provider,
			byte[] appleRevocationTokenCiphertext) {
		Account account = existingIdentity.getAccount();
		if (account.getDeletedAt() != null) {
			throw new IllegalStateException("Account has been deleted");
		}
		if (provider == ProviderType.APPLE && appleRevocationTokenCiphertext != null) {
			existingIdentity.setAppleRevocationTokenCiphertext(appleRevocationTokenCiphertext);
			providers.save(existingIdentity);
		}
		PlayerProfile profile = profiles.findById(account.getId()).orElseThrow();
		return issueSession(account, profile);
	}

	public GuestDtos.SessionResponse createOrResume(GuestDtos.GuestCreateRequest request) {
		if (request.deviceId() == null || request.deviceId().isBlank()) {
			throw new IllegalArgumentException("deviceId is required");
		}
		byte[] deviceHash = sha256(request.deviceId().trim());
		ReentrantLock lock = GUEST_CREATION_LOCKS[Math.floorMod(
				Arrays.hashCode(deviceHash), GUEST_CREATION_LOCKS.length)];
		lock.lock();
		try {
			return guestCreationTransaction.execute(
					status -> createOrResumeInTransaction(request, deviceHash));
		} finally {
			lock.unlock();
		}
	}

	private GuestDtos.SessionResponse createOrResumeInTransaction(
			GuestDtos.GuestCreateRequest request, byte[] deviceHash) {
		ProviderIdentity existing = providers.findByProviderAndDeviceBindingHash(
				ProviderType.GUEST, deviceHash).orElse(null);
		Account account;
		PlayerProfile profile;
		if (existing == null) {
			Instant now = Instant.now(clock);
			account = new Account(UUID.randomUUID().toString(), AccountKind.GUEST, now);
			account = accounts.save(account);
			existing = new ProviderIdentity(UUID.randomUUID().toString(), account, ProviderType.GUEST, now);
			existing.setDeviceBindingHash(deviceHash);
			providers.save(existing);
			String displayName = validDisplayName(request.displayName())
					? request.displayName().trim()
					: "Player" + random.nextInt(900000 + 100000);
			profile = new PlayerProfile(account, displayName, "avatar-01", now);
			profiles.save(profile);
		} else {
			account = existing.getAccount();
			if (account.getDeletedAt() != null) {
				throw new IllegalStateException("Guest account has been deleted");
			}
			// Finding 1 fix: a GUEST device binding whose account has been upgraded to
			// REGISTERED must never issue a guest session. The binding is removed during
			// upgrade (see AccountUpgradeService.upgraded), so this guard is a defence-in-
			// depth check against any path that leaves the binding intact.
			if (account.getKind() != AccountKind.GUEST) {
				throw new IllegalStateException("Guest account has been upgraded");
			}
			profile = profiles.findById(account.getId()).orElseThrow();
		}
		return issueSession(account, profile);
	}

	@Transactional(noRollbackFor = RefreshTokenReuseException.class)
	public GuestDtos.SessionResponse refresh(GuestDtos.RefreshRequest request) {
		byte[] oldHash = sha256(request.refreshToken());
		AuthSession session = sessions.lockByRefreshTokenHash(oldHash).orElse(null);
		if (session == null) {
			RefreshRotation previous = rotations.findByOldTokenHash(oldHash).orElse(null);
			if (previous == null) {
				throw new IllegalArgumentException("Refresh token is invalid or revoked");
			}
			AuthSession priorSession = sessions.lockById(previous.getSessionId()).orElseThrow();
			if (previous.getRequestId().equals(request.requestId())
					&& previous.getReplacementFirstUsedAt() == null
					&& priorSession.getRevokedAt() == null) {
				return decryptResponse(previous.getResponseCiphertext());
			}
			priorSession.revoke(Instant.now(clock));
			throw new RefreshTokenReuseException("Refresh token reuse detected; session revoked");
		}
		session = sessions.lockById(session.getId()).orElseThrow();
		if (session.getRevokedAt() != null) {
			throw new IllegalArgumentException("Refresh token is invalid or revoked");
		}
		if (rotations.findBySessionIdAndRequestId(session.getId(), request.requestId()).isPresent()) {
			session.revoke(Instant.now(clock));
			throw new RefreshTokenReuseException("Refresh request ID was reused; session revoked");
		}
		rotations.findByReplacementTokenHash(oldHash).ifPresent(rotation -> {
			rotation.markReplacementUsed(Instant.now(clock));
			rotations.save(rotation);
		});

		byte[] replacementRaw = randomBytes(32);
		String replacement = Base64.getUrlEncoder().withoutPadding().encodeToString(replacementRaw);
		byte[] replacementHash = sha256(replacement);
		PlayerProfile profile = profiles.findById(session.getAccount().getId()).orElseThrow();
		String access = jwtService.createAccessToken(session.getAccount().getId(), session.getId(), ACCESS_TOKEN_SECONDS);
		GuestDtos.SessionResponse response = response(session, profile, access, replacement);
		session.setRefreshTokenHash(replacementHash);
		session.markUsed(Instant.now(clock));
		sessions.save(session);
		rotations.save(new RefreshRotation(session.getId(), oldHash, request.requestId(), replacementHash,
				encryptResponse(response), Instant.now(clock)));
		return response;
	}

	@Transactional
	public void revoke(String sessionId) {
		AuthSession session = sessions.findById(sessionId).orElseThrow();
		session.revoke(Instant.now(clock));
		sessions.save(session);
	}

	@Transactional
	public void revoke(String accountId, String sessionId) {
		AuthSession session = sessions.findById(sessionId).orElseThrow();
		if (!session.getAccount().getId().equals(accountId)) {
			throw new IllegalArgumentException("Session does not belong to authenticated account");
		}
		session.revoke(Instant.now(clock));
		sessions.save(session);
	}

	private GuestDtos.SessionResponse issueSession(Account account, PlayerProfile profile) {
		String sessionId = UUID.randomUUID().toString();
		byte[] refreshRaw = randomBytes(32);
		String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(refreshRaw);
		AuthSession session = new AuthSession(
				sessionId, account, sha256(refreshToken), Instant.now(clock));
		sessions.save(session);
		String accessToken = jwtService.createAccessToken(account.getId(), sessionId, ACCESS_TOKEN_SECONDS);
		return response(session, profile, accessToken, refreshToken);
	}

	private GuestDtos.SessionResponse response(
			AuthSession session, PlayerProfile profile, String accessToken, String refreshToken) {
		return new GuestDtos.SessionResponse(
				session.getAccount().getId(),
				session.getAccount().getId(),
				profile.getDisplayName(),
				session.getId(),
				accessToken,
				refreshToken,
				ACCESS_TOKEN_SECONDS,
				"Guest sessions may be lost if the app session or device is lost. Losing the guest session means losing the guest account.");
	}

	private byte[] encryptResponse(GuestDtos.SessionResponse response) {
		try {
			return secretCipher.encrypt(objectMapper.writeValueAsBytes(response));
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("Could not encode refresh rotation response", exception);
		}
	}

	private GuestDtos.SessionResponse decryptResponse(byte[] encrypted) {
		try {
			return objectMapper.readValue(secretCipher.decrypt(encrypted), GuestDtos.SessionResponse.class);
		} catch (IOException exception) {
			throw new IllegalStateException("Could not decode refresh rotation response", exception);
		}
	}

	private byte[] randomBytes(int size) {
		byte[] value = new byte[size];
		random.nextBytes(value);
		return value;
	}

	private byte[] sha256(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		} catch (Exception exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private boolean validDisplayName(String displayName) {
		if (displayName == null) return false;
		String value = displayName.trim();
		if (value.length() < 3 || value.length() > 20) return false;
		return value.matches("[A-Za-z0-9 ]+");
	}

	private static ReentrantLock[] createGuestCreationLocks() {
		ReentrantLock[] locks = new ReentrantLock[64];
		for (int index = 0; index < locks.length; index++) {
			locks[index] = new ReentrantLock();
		}
		return locks;
	}
}
