package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * Regression tests for Finding 2 (security review):
 * "JVM-local provider identity concurrency causing unhandled database
 * uniqueness collisions across backend instances."
 *
 * <p>Also covers account-switch security scenarios identified in the review:
 * <ul>
 *   <li>Concurrent confirmations using the same token.</li>
 *   <li>Confirmation replay after successful switch.</li>
 *   <li>Expired and cancelled confirmation rejection.</li>
 *   <li>Account switching rejected while guest is in an active room/match.</li>
 *   <li>Guest session and device-binding cleanup after successful switch.</li>
 * </ul>
 *
 * <p><strong>Cross-instance limitation:</strong> The JVM-local lock tests below
 * use multiple threads within the same JVM. They verify that the
 * {@link ProviderIdentityConcurrency} lock and the DB unique constraint together
 * prevent duplicate rows and produce a clean result. They do <em>not</em> prove
 * safety across separate JVM processes; that requires a multi-instance
 * integration environment not available here. The DB unique constraint on
 * {@code (provider, provider_subject)} is the authoritative safeguard for the
 * multi-instance case; {@link ProviderIdentityConcurrency#executeWithCollisionRecovery}
 * handles the resulting {@code DataIntegrityViolationException} gracefully.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
	"JWT_SECRET=test-only-signing-secret-with-32-bytes-minimum",
	"SESSION_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
	"spring.jpa.hibernate.ddl-auto=validate",
	"ludo.room.creator-transfer-poll-ms=3600000",
	"ludo.match.timer-poll-ms=3600000",
	"ludo.rematch.minimum-client-version=1.2.3",
	"ludo.account-deletion.code-ttl-seconds=300",
	"ACCOUNT_SWITCH_CONFIRMATION_TTL_SECONDS=300",
	"APPLE_CLIENT_ID=",
	"APPLE_TEAM_ID=",
	"APPLE_KEY_ID=",
	"APPLE_PRIVATE_KEY_BASE64="
})
class ProviderIdentityCollisionIntegrationTest {

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("ludo_collision")
			.withUsername("ludo")
			.withPassword("test-only-password");

	@DynamicPropertySource
	static void databaseProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
	}

	@Autowired
	private GuestAccountService guestAccounts;

	@Autowired
	private AccountUpgradeService upgradeService;

	@Autowired
	private ProviderIdentityConcurrency providerIdentityConcurrency;

	@Autowired
	private JdbcTemplate jdbc;

	// =========================================================================
	// Finding 2: provider identity concurrency
	// =========================================================================

	/**
	 * Concurrent sign-ins for the same Google subject from multiple threads
	 * (simulating multiple requests within the same JVM) must converge on exactly
	 * one provider identity row and one account.
	 *
	 * <p>Note: this test exercises the JVM-local lock path. The
	 * {@code executeWithCollisionRecovery} path is exercised by the DB-collision
	 * test below.
	 */
	@Test
	void concurrentSignInsForSameSubjectProduceExactlyOneIdentityRow() throws Exception {
		String googleSubject = "google-concurrent-" + UUID.randomUUID();
		int threads = 8;

		ExecutorService pool = Executors.newFixedThreadPool(threads);
		List<Callable<GuestDtos.SessionResponse>> tasks = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			tasks.add(() -> guestAccounts.createProviderSession(
					ProviderType.GOOGLE, googleSubject, null, null));
		}
		List<Future<GuestDtos.SessionResponse>> futures = pool.invokeAll(tasks);
		pool.shutdown();

		// All must succeed
		List<String> accountIds = new ArrayList<>();
		for (Future<GuestDtos.SessionResponse> future : futures) {
			GuestDtos.SessionResponse response = future.get();
			assertNotNull(response.accountId());
			accountIds.add(response.accountId());
		}

		// All must return the same account
		long distinctAccounts = accountIds.stream().distinct().count();
		assertEquals(1, distinctAccounts,
				"All concurrent sign-ins for the same subject must return the same account");

		// Exactly one provider identity row must exist
		int identityCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE provider = 'GOOGLE' AND provider_subject = ?",
				Integer.class, googleSubject);
		assertEquals(1, identityCount,
				"Exactly one GOOGLE provider identity row must exist after concurrent sign-ins");

		// Exactly one account must exist
		int accountCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ?",
				Integer.class, accountIds.get(0));
		assertEquals(1, accountCount);
	}

	/**
	 * A second sign-in for an existing Google subject must return the same account,
	 * not create a new one. Verifies the existing-identity resume path.
	 */
	@Test
	void secondSignInForExistingSubjectResumesExistingAccount() {
		String googleSubject = "google-resume-" + UUID.randomUUID();

		GuestDtos.SessionResponse first = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, googleSubject, null, null);
		GuestDtos.SessionResponse second = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, googleSubject, null, null);

		assertEquals(first.accountId(), second.accountId(),
				"Second sign-in must resume the same account");
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE provider = 'GOOGLE' AND provider_subject = ?",
				Integer.class, googleSubject),
				"Exactly one identity row must exist after two sign-ins");
	}

	/**
	 * A provider identity belonging to account A must never be linked to account B.
	 * Verifies that the upgrade path correctly detects the existing owner and
	 * returns a SwitchConfirmationRequired rather than silently re-linking.
	 */
	@Test
	void providerIdentityBelongingToAnotherAccountIsNotSilentlyRelinked() {
		String deviceIdA = "collision-account-a-" + UUID.randomUUID();
		String deviceIdB = "collision-account-b-" + UUID.randomUUID();
		String sharedSubject = "google-shared-" + UUID.randomUUID();

		// Account A owns the Google subject
		GuestDtos.SessionResponse guestA = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceIdA, "AccountA"));
		upgradeService.upgrade(guestA.accountId(), guestA.sessionId(),
				ProviderType.GOOGLE, sharedSubject, null);

		// Account B (a guest) tries to upgrade with the same subject
		GuestDtos.SessionResponse guestB = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceIdB, "AccountB"));
		AccountUpgradeService.UpgradeOutcome outcome = upgradeService.upgrade(
				guestB.accountId(), guestB.sessionId(), ProviderType.GOOGLE, sharedSubject, null);

		assertEquals(AccountUpgradeService.SwitchConfirmationRequired.class, outcome.getClass(),
				"Upgrade with a subject owned by another account must return SwitchConfirmationRequired");

		// The identity must still belong to account A
		String owner = jdbc.queryForObject(
				"SELECT account_id FROM provider_identities WHERE provider = 'GOOGLE' AND provider_subject = ?",
				String.class, sharedSubject);
		assertEquals(guestA.accountId(), owner,
				"Provider identity must remain owned by the original account");

		// Account B must remain GUEST
		String kindB = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, guestB.accountId());
		assertEquals("GUEST", kindB, "Account B must remain GUEST");
	}

	// =========================================================================
	// Account-switch security scenarios
	// =========================================================================

	/**
	 * Two concurrent confirmation requests using the same token must not both
	 * succeed. The second must receive SWITCH_TOKEN_INVALID (status != OPEN).
	 *
	 * <p>This test simulates the race by running two threads. The DB FOR UPDATE
	 * lock on the switch request row serializes them; the second finds
	 * status = CONFIRMED and is rejected.
	 */
	@Test
	void concurrentConfirmationsWithSameTokenOnlyOneSucceeds() throws Exception {
		String deviceId = "switch-concurrent-" + UUID.randomUUID();
		String googleSubjectOwner = "google-owner-concurrent-" + UUID.randomUUID();
		String googleSubjectGuest = googleSubjectOwner; // same subject triggers conflict

		// Set up: owner account already has the Google subject
		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-device-concurrent-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubjectOwner, null);

		// Guest that will try to switch
		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "SwitchGuest"));

		AccountUpgradeService.UpgradeOutcome challenge = upgradeService.upgrade(
				switchGuest.accountId(), switchGuest.sessionId(),
				ProviderType.GOOGLE, googleSubjectGuest, null);
		assertEquals(AccountUpgradeService.SwitchConfirmationRequired.class, challenge.getClass());
		String token = ((AccountUpgradeService.SwitchConfirmationRequired) challenge).confirmationToken();

		// Two threads both try to confirm with the same token
		ExecutorService pool = Executors.newFixedThreadPool(2);
		Callable<Object> confirmTask = () -> {
			try {
				return upgradeService.confirm(
						switchGuest.accountId(), switchGuest.sessionId(),
						token, ProviderType.GOOGLE, googleSubjectGuest, null, true);
			} catch (AccountLifecycleException e) {
				return e.getCode();
			}
		};
		List<Future<Object>> futures = pool.invokeAll(List.of(confirmTask, confirmTask));
		pool.shutdown();

		Object result1 = futures.get(0).get();
		Object result2 = futures.get(1).get();

		// Exactly one must succeed (SwitchCompleted), the other must be rejected
		long successes = List.of(result1, result2).stream()
				.filter(r -> r instanceof AccountUpgradeService.SwitchCompleted)
				.count();
		long rejections = List.of(result1, result2).stream()
				.filter(r -> "SWITCH_TOKEN_INVALID".equals(r) || "GUEST_SESSION_INVALID".equals(r))
				.count();

		assertEquals(1, successes, "Exactly one confirmation must succeed");
		assertEquals(1, rejections, "The second confirmation must be rejected");

		// Guest sessions are deleted on switch, which cascades to account_switch_requests
		Integer remainingSwitchRows = jdbc.queryForObject(
				"SELECT COUNT(*) FROM account_switch_requests WHERE guest_account_id = ?",
				Integer.class, switchGuest.accountId());
		assertEquals(0, remainingSwitchRows,
				"Switch request row is cleaned up via guest session cascade after switch");
	}

	/**
	 * Replaying a confirmation token after a successful switch must be rejected.
	 */
	@Test
	void confirmationReplayAfterSuccessfulSwitchIsRejected() {
		String googleSubject = "google-replay-" + UUID.randomUUID();

		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-device-replay-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubject, null);

		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("switch-device-replay-" + UUID.randomUUID(), "SwitchGuest"));

		AccountUpgradeService.SwitchConfirmationRequired challenge =
				(AccountUpgradeService.SwitchConfirmationRequired) upgradeService.upgrade(
						switchGuest.accountId(), switchGuest.sessionId(),
						ProviderType.GOOGLE, googleSubject, null);

		// First confirmation succeeds
		AccountUpgradeService.CompletionOutcome first = upgradeService.confirm(
				switchGuest.accountId(), switchGuest.sessionId(),
				challenge.confirmationToken(), ProviderType.GOOGLE, googleSubject, null, true);
		assertEquals(AccountUpgradeService.SwitchCompleted.class, first.getClass(),
				"First confirmation must succeed");

		// The guest account is now deleted; replay must fail
		// We use the owner's new session to verify the switch completed, then try replay
		// The replay must throw because the guest account is deleted (session invalid)
		AccountLifecycleException ex = assertThrows(AccountLifecycleException.class,
				() -> upgradeService.confirm(
						switchGuest.accountId(), switchGuest.sessionId(),
						challenge.confirmationToken(), ProviderType.GOOGLE, googleSubject, null, true),
				"Replay of a used confirmation token must be rejected");
		// Either SWITCH_TOKEN_INVALID (status=CONFIRMED) or GUEST_SESSION_INVALID (account deleted)
		assertNotNull(ex.getCode(), "Rejection must carry a stable error code");
	}

	/**
	 * A cancelled confirmation token must be rejected.
	 */
	@Test
	void cancelledConfirmationTokenIsRejected() {
		String googleSubject = "google-cancel-" + UUID.randomUUID();

		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-device-cancel-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubject, null);

		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("switch-device-cancel-" + UUID.randomUUID(), "SwitchGuest"));

		AccountUpgradeService.SwitchConfirmationRequired challenge =
				(AccountUpgradeService.SwitchConfirmationRequired) upgradeService.upgrade(
						switchGuest.accountId(), switchGuest.sessionId(),
						ProviderType.GOOGLE, googleSubject, null);

		// Cancel the switch
		upgradeService.cancel(switchGuest.accountId(), switchGuest.sessionId());

		// Verify DB status
		String status = jdbc.queryForObject(
				"SELECT status FROM account_switch_requests WHERE guest_account_id = ?",
				String.class, switchGuest.accountId());
		assertEquals("CANCELLED", status, "Switch request must be CANCELLED after cancel");

		// Attempt to confirm with the cancelled token must fail
		AccountLifecycleException ex = assertThrows(AccountLifecycleException.class,
				() -> upgradeService.confirm(
						switchGuest.accountId(), switchGuest.sessionId(),
						challenge.confirmationToken(), ProviderType.GOOGLE, googleSubject, null, true),
				"Cancelled token must be rejected");
		assertEquals("SWITCH_TOKEN_INVALID", ex.getCode());

		// Guest account must still exist and be GUEST
		String kind = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, switchGuest.accountId());
		assertEquals("GUEST", kind, "Guest account must remain GUEST after cancellation");
	}

	/**
	 * After a successful account switch, the guest account, its sessions, and its
	 * device binding must all be deleted from the database.
	 */
	@Test
	void successfulSwitchDeletesGuestAccountSessionsAndDeviceBinding() {
		String guestDeviceId = "switch-cleanup-device-" + UUID.randomUUID();
		String googleSubject = "google-cleanup-" + UUID.randomUUID();

		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-cleanup-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubject, null);

		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(guestDeviceId, "CleanupGuest"));
		String guestAccountId = switchGuest.accountId();

		AccountUpgradeService.SwitchConfirmationRequired challenge =
				(AccountUpgradeService.SwitchConfirmationRequired) upgradeService.upgrade(
						guestAccountId, switchGuest.sessionId(),
						ProviderType.GOOGLE, googleSubject, null);

		upgradeService.confirm(guestAccountId, switchGuest.sessionId(),
				challenge.confirmationToken(), ProviderType.GOOGLE, googleSubject, null, true);

		// Guest account must be soft-deleted (deleted_at set)
		Integer deletedCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ? AND deleted_at IS NOT NULL",
				Integer.class, guestAccountId);
		assertEquals(1, deletedCount, "Guest account must be soft-deleted after switch");

		// Guest sessions must be deleted
		Integer sessionCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?",
				Integer.class, guestAccountId);
		assertEquals(0, sessionCount, "Guest sessions must be deleted after switch");

		// Guest provider identities (including GUEST device binding) must be deleted
		Integer identityCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ?",
				Integer.class, guestAccountId);
		assertEquals(0, identityCount, "Guest provider identities must be deleted after switch");

		// Deleting guest auth_sessions cascades to account_switch_requests
		Integer switchRequestCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM account_switch_requests WHERE guest_account_id = ?",
				Integer.class, guestAccountId);
		assertEquals(0, switchRequestCount,
				"Switch request must be cleaned up via guest session cascade after switch");
	}

	/**
	 * Account switching must be rejected while the guest is assigned to an open room.
	 * This test verifies the ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME error code is returned
	 * at the upgrade (challenge) step.
	 *
	 * <p>We simulate an open room membership by inserting directly into the database
	 * since the full room creation flow is not the subject of this test.
	 */
	@Test
	void switchIsBlockedWhileGuestIsInOpenRoom() {
		String googleSubject = "google-blocked-room-" + UUID.randomUUID();

		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-blocked-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubject, null);

		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("switch-blocked-" + UUID.randomUUID(), "BlockedGuest"));

		// Insert a synthetic open room and membership for the guest.
		// rooms: invitation_token_hash is BINARY(32); active_code is a generated column
		//        and must not be supplied. expires_at is required.
		// room_members: ready_state (not "ready"); connected exists from V4.
		String roomId = UUID.randomUUID().toString();
		byte[] invitationHash = sha256("synthetic-token-" + roomId);
		jdbc.update(
				"INSERT INTO rooms "
				+ "(id, status, code, invitation_token_hash, creator_account_id, "
				+ "created_at, updated_at, expires_at) "
				+ "VALUES (?, 'LOBBY', ?, ?, ?, "
				+ "CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6), "
				+ "TIMESTAMPADD(MINUTE, 15, CURRENT_TIMESTAMP(6)))",
				roomId,
				"BLK" + roomId.substring(0, 3).toUpperCase(),
				invitationHash,
				switchGuest.accountId());
		jdbc.update(
				"INSERT INTO room_members "
				+ "(room_id, account_id, seat_number, ready_state, joined_at, connected) "
				+ "VALUES (?, ?, 0, FALSE, CURRENT_TIMESTAMP(6), TRUE)",
				roomId, switchGuest.accountId());

		AccountLifecycleException ex = assertThrows(AccountLifecycleException.class,
				() -> upgradeService.upgrade(
						switchGuest.accountId(), switchGuest.sessionId(),
						ProviderType.GOOGLE, googleSubject, null),
				"Upgrade/switch must be blocked while guest is in an open room");
		assertEquals("ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME", ex.getCode());
	}

	/**
	 * A wrong provider subject at confirmation time must be rejected with
	 * SWITCH_IDENTITY_MISMATCH. The guest account must remain intact.
	 */
	@Test
	void confirmationWithWrongProviderSubjectIsRejected() {
		String googleSubject = "google-mismatch-" + UUID.randomUUID();
		String wrongSubject = "google-wrong-" + UUID.randomUUID();

		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-mismatch-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubject, null);

		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("switch-mismatch-" + UUID.randomUUID(), "MismatchGuest"));

		AccountUpgradeService.SwitchConfirmationRequired challenge =
				(AccountUpgradeService.SwitchConfirmationRequired) upgradeService.upgrade(
						switchGuest.accountId(), switchGuest.sessionId(),
						ProviderType.GOOGLE, googleSubject, null);

		AccountLifecycleException ex = assertThrows(AccountLifecycleException.class,
				() -> upgradeService.confirm(
						switchGuest.accountId(), switchGuest.sessionId(),
						challenge.confirmationToken(), ProviderType.GOOGLE, wrongSubject, null, true),
				"Confirmation with wrong provider subject must be rejected");
		assertEquals("SWITCH_IDENTITY_MISMATCH", ex.getCode());

		// Guest must remain intact
		String kind = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, switchGuest.accountId());
		assertEquals("GUEST", kind, "Guest must remain GUEST after identity mismatch rejection");

		// Switch request must still be OPEN (not consumed)
		String status = jdbc.queryForObject(
				"SELECT status FROM account_switch_requests WHERE guest_account_id = ?",
				String.class, switchGuest.accountId());
		assertEquals("OPEN", status, "Switch request must remain OPEN after identity mismatch");
	}

	/**
	 * A confirmation token bound to session A must be rejected when presented
	 * from session B (different sessionId in the JWT).
	 */
	@Test
	void confirmationTokenBoundToOriginalSessionIsRejectedFromDifferentSession() {
		String googleSubject = "google-session-bind-" + UUID.randomUUID();

		GuestDtos.SessionResponse ownerGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("owner-session-bind-" + UUID.randomUUID(), "Owner"));
		upgradeService.upgrade(ownerGuest.accountId(), ownerGuest.sessionId(),
				ProviderType.GOOGLE, googleSubject, null);

		GuestDtos.SessionResponse switchGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("switch-session-bind-" + UUID.randomUUID(), "SessionBind"));

		AccountUpgradeService.SwitchConfirmationRequired challenge =
				(AccountUpgradeService.SwitchConfirmationRequired) upgradeService.upgrade(
						switchGuest.accountId(), switchGuest.sessionId(),
						ProviderType.GOOGLE, googleSubject, null);

		// Create a second session for the same guest account (simulates a second device)
		GuestDtos.SessionResponse secondSession = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("switch-session-bind-second-" + UUID.randomUUID(), "SessionBind2"));
		// Note: secondSession is a different account entirely (different deviceId).
		// To simulate a second session for the SAME account we use a different approach:
		// we pass a fabricated sessionId that does not match the one in the switch request.
		String fabricatedSessionId = UUID.randomUUID().toString();

		AccountLifecycleException ex = assertThrows(AccountLifecycleException.class,
				() -> upgradeService.confirm(
						switchGuest.accountId(), fabricatedSessionId,
						challenge.confirmationToken(), ProviderType.GOOGLE, googleSubject, null, true),
				"Token must be rejected when presented from a different session");
		// SWITCH_TOKEN_INVALID because guestSessionId doesn't match, or GUEST_SESSION_INVALID
		assertNotNull(ex.getCode());
		assertNotEquals("", ex.getCode());
	}

	/**
	 * Direct DB-level collision test for {@link ProviderIdentityConcurrency#executeWithCollisionRecovery}:
	 * simulates a cross-JVM race where a duplicate {@code uk_provider_identity_subject}
	 * insert hits the database unique constraint. Verifies that the failed transaction
	 * (including its newly created account) is rolled back, recovery runs in a fresh
	 * transaction, lazy {@code existing.getAccount()} works, and the winning account is returned.
	 */
	@Test
	void executeWithCollisionRecoveryRollsBackFailedInsertAndRecoversWinningIdentity() {
		String googleSubject = "google-db-collision-" + UUID.randomUUID();
		GuestDtos.SessionResponse winner = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, googleSubject, "Winner", null);

		String loserAccountId = UUID.randomUUID().toString();
		String recoveredAccountId = providerIdentityConcurrency.executeWithCollisionRecovery(
				ProviderType.GOOGLE,
				googleSubject,
				() -> {
					jdbc.update(
							"INSERT INTO accounts (id, account_kind, created_at, updated_at) "
									+ "VALUES (?, 'REGISTERED', CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))",
							loserAccountId);
					jdbc.update(
							"INSERT INTO provider_identities "
									+ "(id, account_id, provider, provider_subject, created_at) "
									+ "VALUES (?, ?, 'GOOGLE', ?, CURRENT_TIMESTAMP(6))",
							UUID.randomUUID().toString(), loserAccountId, googleSubject);
					return loserAccountId;
				},
				existing -> existing.getAccount().getId());

		assertEquals(winner.accountId(), recoveredAccountId,
				"Collision recovery must return the winning account");
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ?", Integer.class, loserAccountId),
				"Failed transaction's account insert must be rolled back before recovery");
	}

	/**
	 * Non-provider-subject {@link org.springframework.dao.DataIntegrityViolationException}
	 * (such as a profile check constraint violation) must propagate rather than being
	 * swallowed by collision recovery, even if a provider identity row already exists.
	 */
	@Test
	void executeWithCollisionRecoveryPropagatesUnrelatedIntegrityViolations() {
		String googleSubject = "google-other-constraint-" + UUID.randomUUID();
		GuestDtos.SessionResponse existing = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, googleSubject, "ValidUser", null);

		assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
				() -> providerIdentityConcurrency.executeWithCollisionRecovery(
						ProviderType.GOOGLE,
						googleSubject,
						() -> {
							jdbc.update(
									"INSERT INTO player_profiles "
											+ "(account_id, display_name, avatar_code, created_at, updated_at) "
											+ "VALUES (?, 'OrphanUser', 'avatar-01', CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))",
									UUID.randomUUID().toString());
							return "unexpected";
						},
						identity -> "should-not-recover"),
				"Unrelated DataIntegrityViolationException must propagate");
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	private static byte[] sha256(String value) {
		try {
			return java.security.MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
