package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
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
 * Regression tests for Finding 1 (security review):
 * "Upgraded account resumable via old deviceId".
 *
 * <p>Verifies that:
 * <ol>
 *   <li>An ordinary guest can resume using its original device ID.</li>
 *   <li>A guest can upgrade successfully (account kind becomes REGISTERED,
 *       account/profile IDs are preserved).</li>
 *   <li>The original device ID cannot resume the upgraded registered account
 *       through {@code POST /api/v1/auth/guest}.</li>
 *   <li>The GUEST provider_identities row is deleted during upgrade.</li>
 *   <li>A failed upgrade (provider already owned by another account) does not
 *       change the guest account kind or remove the device binding.</li>
 * </ol>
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
	"APPLE_CLIENT_ID=",
	"APPLE_TEAM_ID=",
	"APPLE_KEY_ID=",
	"APPLE_PRIVATE_KEY_BASE64="
})
class GuestUpgradeSecurityIntegrationTest {

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("ludo_upgrade_security")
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
	private JdbcTemplate jdbc;

	// -------------------------------------------------------------------------
	// Test 1: ordinary guest resume still works
	// -------------------------------------------------------------------------

	@Test
	void ordinaryGuestCanBeResumedByOriginalDeviceId() {
		String deviceId = "upgrade-security-resume-" + UUID.randomUUID();

		GuestDtos.SessionResponse first = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "Player One"));
		GuestDtos.SessionResponse second = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "Ignored Name"));

		assertEquals(first.accountId(), second.accountId(),
				"Same deviceId must resume the same guest account");
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ?", Integer.class, first.accountId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? AND provider = 'GUEST'",
				Integer.class, first.accountId()),
				"GUEST provider identity must still exist for an unupgraded guest");
	}

	// -------------------------------------------------------------------------
	// Test 2: successful upgrade preserves account/profile IDs and kind
	// -------------------------------------------------------------------------

	@Test
	void upgradeChangesKindToRegisteredAndPreservesAccountId() {
		String deviceId = "upgrade-security-upgrade-" + UUID.randomUUID();
		String googleSubject = "google-subject-upgrade-" + UUID.randomUUID();

		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "Upgrader"));
		String guestAccountId = guest.accountId();
		String guestSessionId = guest.sessionId();

		AccountUpgradeService.UpgradeOutcome outcome = upgradeService.upgrade(
				guestAccountId, guestSessionId, ProviderType.GOOGLE, googleSubject, null);

		assertNotNull(outcome, "Upgrade must return an outcome");
		assertEquals(AccountUpgradeService.UpgradeResponse.class, outcome.getClass(),
				"Upgrade with a fresh provider subject must return UpgradeResponse (LINKED)");

		AccountUpgradeService.UpgradeResponse linked = (AccountUpgradeService.UpgradeResponse) outcome;
		assertEquals(guestAccountId, linked.accountId(),
				"Account ID must be preserved after upgrade");

		// Verify DB state
		String kind = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, guestAccountId);
		assertEquals("REGISTERED", kind, "Account kind must be REGISTERED after upgrade");

		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? AND provider = 'GOOGLE'",
				Integer.class, guestAccountId),
				"GOOGLE provider identity must exist after upgrade");
	}

	// -------------------------------------------------------------------------
	// Test 3 (Finding 1 primary): GUEST device binding is deleted during upgrade
	// -------------------------------------------------------------------------

	@Test
	void guestDeviceBindingIsDeletedAfterUpgrade() {
		String deviceId = "upgrade-security-binding-" + UUID.randomUUID();
		String googleSubject = "google-subject-binding-" + UUID.randomUUID();

		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "BindingTest"));
		String guestAccountId = guest.accountId();

		// Confirm binding exists before upgrade
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? AND provider = 'GUEST'",
				Integer.class, guestAccountId),
				"GUEST binding must exist before upgrade");

		upgradeService.upgrade(guestAccountId, guest.sessionId(), ProviderType.GOOGLE, googleSubject, null);

		// Binding must be gone after upgrade
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? AND provider = 'GUEST'",
				Integer.class, guestAccountId),
				"GUEST device binding must be deleted after upgrade (Finding 1 fix)");
	}

	// -------------------------------------------------------------------------
	// Test 4 (Finding 1 primary): old deviceId cannot resume the registered account
	// -------------------------------------------------------------------------

	@Test
	void oldDeviceIdCannotResumeUpgradedRegisteredAccount() {
		String deviceId = "upgrade-security-takeover-" + UUID.randomUUID();
		String googleSubject = "google-subject-takeover-" + UUID.randomUUID();

		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "TakeoverTarget"));
		upgradeService.upgrade(guest.accountId(), guest.sessionId(), ProviderType.GOOGLE, googleSubject, null);

		// Attempting to resume via the old deviceId must fail, not issue a session
		// for the registered account. The GUEST binding is gone so a new guest account
		// would be created — but we verify no session for the registered account is
		// returned by checking that the returned accountId differs.
		GuestDtos.SessionResponse resumed = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "Attacker"));

		// A new guest account is created (binding was deleted), not the registered one
		assertNotNull(resumed.accountId(), "A new guest account is created for the recycled deviceId");
		// The critical assertion: the resumed account must NOT be the registered account
		String resumedKind = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, resumed.accountId());
		assertEquals("GUEST", resumedKind,
				"The account returned for the old deviceId after upgrade must be a new GUEST, "
				+ "never the REGISTERED account (Finding 1 fix)");

		// Verify the registered account is untouched
		String registeredKind = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, guest.accountId());
		assertEquals("REGISTERED", registeredKind,
				"The original registered account must remain REGISTERED");
	}

	// -------------------------------------------------------------------------
	// Test 5 (Finding 1 defence-in-depth): kind guard rejects REGISTERED account
	// even if the GUEST binding somehow survived (simulated by direct DB insert)
	// -------------------------------------------------------------------------

	@Test
	void kindGuardRejectsRegisteredAccountEvenIfBindingExists() {
		String deviceId = "upgrade-security-guard-" + UUID.randomUUID();
		String googleSubject = "google-subject-guard-" + UUID.randomUUID();

		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(deviceId, "GuardTest"));
		String guestAccountId = guest.accountId();

		// Upgrade the account (this deletes the GUEST binding)
		upgradeService.upgrade(guestAccountId, guest.sessionId(), ProviderType.GOOGLE, googleSubject, null);

		// Simulate a scenario where the GUEST binding was NOT deleted (e.g., a bug in
		// a future code path) by re-inserting it directly into the database.
		byte[] deviceHash = sha256(deviceId.trim());
		jdbc.update(
				"INSERT INTO provider_identities (id, account_id, provider, device_binding_hash, created_at) "
				+ "VALUES (?, ?, 'GUEST', ?, CURRENT_TIMESTAMP(6))",
				UUID.randomUUID().toString(), guestAccountId, deviceHash);

		// The defence-in-depth kind check must still reject the resume attempt
		assertThrows(IllegalStateException.class,
				() -> guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(deviceId, "Attacker")),
				"Defence-in-depth kind guard must reject a REGISTERED account even if the GUEST binding exists");
	}

	// -------------------------------------------------------------------------
	// Test 6: failed upgrade (provider owned by another account) leaves guest intact
	// -------------------------------------------------------------------------

	@Test
	void failedUpgradeDueToConflictLeavesGuestAccountIntact() {
		// Create a registered account that already owns the Google subject
		String existingDeviceId = "upgrade-security-existing-" + UUID.randomUUID();
		String sharedGoogleSubject = "google-subject-shared-" + UUID.randomUUID();

		GuestDtos.SessionResponse existingGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(existingDeviceId, "ExistingUser"));
		upgradeService.upgrade(existingGuest.accountId(), existingGuest.sessionId(),
				ProviderType.GOOGLE, sharedGoogleSubject, null);

		// Now a different guest tries to upgrade with the same Google subject
		String conflictDeviceId = "upgrade-security-conflict-" + UUID.randomUUID();
		GuestDtos.SessionResponse conflictGuest = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(conflictDeviceId, "ConflictGuest"));

		AccountUpgradeService.UpgradeOutcome outcome = upgradeService.upgrade(
				conflictGuest.accountId(), conflictGuest.sessionId(),
				ProviderType.GOOGLE, sharedGoogleSubject, null);

		// Must return a SwitchConfirmationRequired, not an UpgradeResponse
		assertEquals(AccountUpgradeService.SwitchConfirmationRequired.class, outcome.getClass(),
				"Conflict must return SwitchConfirmationRequired");

		// The conflict guest account must remain GUEST and its GUEST binding must be intact
		String conflictKind = jdbc.queryForObject(
				"SELECT account_kind FROM accounts WHERE id = ?", String.class, conflictGuest.accountId());
		assertEquals("GUEST", conflictKind,
				"Conflict guest account must remain GUEST after a failed upgrade");

		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? AND provider = 'GUEST'",
				Integer.class, conflictGuest.accountId()),
				"GUEST device binding must be intact after a failed upgrade");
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
