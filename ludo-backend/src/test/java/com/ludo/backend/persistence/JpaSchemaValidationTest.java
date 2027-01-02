package com.ludo.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;

import com.ludo.backend.match.MatchDtos;
import com.ludo.backend.match.RematchClientCompatibility;
import com.ludo.backend.match.RematchService;
import com.ludo.backend.match.MatchService;
import com.ludo.backend.match.MatchTimerScheduler;
import com.ludo.backend.moderation.ModerationService;
import com.ludo.backend.history.PlayerHistoryService;
import com.ludo.backend.identity.Account;
import com.ludo.backend.identity.AccountDeletionService;
import com.ludo.backend.identity.AccountKind;
import com.ludo.backend.identity.AccountRepository;
import com.ludo.backend.identity.AccountLifecycleException;
import com.ludo.backend.identity.AccountUpgradeService;
import com.ludo.backend.identity.GuestAccountService;
import com.ludo.backend.identity.GuestDtos;
import com.ludo.backend.identity.JwtService;
import com.ludo.backend.identity.PlayerProfile;
import com.ludo.backend.identity.PlayerProfileRepository;
import com.ludo.backend.identity.ProviderType;
import com.ludo.backend.identity.ProviderIdentityVerifier;
import com.ludo.backend.identity.SecretCipher;
import com.ludo.backend.realtime.RealtimeTicketService;
import com.ludo.backend.rooms.RoomDtos;
import com.ludo.backend.rooms.RoomLifecycleScheduler;
import com.ludo.backend.rooms.RoomService;
import java.util.UUID;
import java.util.Map;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
	"JWT_SECRET=test-only-signing-secret-with-32-bytes-minimum",
	"SESSION_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
	"spring.jpa.hibernate.ddl-auto=validate",
	"ludo.room.creator-transfer-poll-ms=3600000",
	"ludo.match.timer-poll-ms=3600000",
	"ludo.rematch.minimum-client-version=1.2.3",
	"ludo.account-deletion.code-ttl-seconds=300",
	"GOOGLE_CLIENT_ID=test-google-client-id",
	"APPLE_CLIENT_ID=",
	"APPLE_TEAM_ID=",
	"APPLE_KEY_ID=",
	"APPLE_PRIVATE_KEY_BASE64="
})
class JpaSchemaValidationTest {
	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("ludo_validation")
			.withUsername("ludo")
			.withPassword("test-only-password");

	@DynamicPropertySource
	static void databaseProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
	}

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private RoomService rooms;

	@Autowired
	private RoomLifecycleScheduler roomLifecycleScheduler;

	@Autowired
	private MatchService matches;

	@Autowired
	private RematchService rematches;

	@Autowired
	private MatchTimerScheduler timerScheduler;

	@Autowired
	private RealtimeTicketService realtimeTickets;

	@Autowired
	private ModerationService moderation;

	@LocalServerPort
	private int port;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private GuestAccountService guestAccounts;

	@Autowired
	private AccountUpgradeService accountUpgrades;

	@MockitoSpyBean
	private ProviderIdentityVerifier providerIdentityVerifier;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private AccountDeletionService accountDeletions;

	@Autowired
	private AccountRepository accounts;

	@Autowired
	private PlayerProfileRepository profiles;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private SecretCipher secretCipher;

	@Autowired
	private PlayerHistoryService playerHistory;

	@Test
	void migrationsRunAndHibernateValidatesMappingsAgainstMysql() {
		assertNotNull(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Integer.class));
	}

	@Test
	void lobbyActivityRenewsInactivityDeadlineAndRestartRecoveryExcludesOutageTime() {
		String creator = createTestAccount("LobbyActivityCreator");
		String guest = createTestAccount("LobbyActivityGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);

		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		assertLobbyHasFreshInactivityDeadline(room.roomId());

		rooms.setReady(creator, room.roomId(), true);
		assertLobbyHasFreshInactivityDeadline(room.roomId());

		rooms.leave(guest, room.roomId());
		assertLobbyHasFreshInactivityDeadline(room.roomId());

		jdbc.update("UPDATE rooms SET expires_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) "
				+ "WHERE id = ?", room.roomId());
		rooms.recoverLobbyInactivityDeadlines();
		assertLobbyHasFreshInactivityDeadline(room.roomId());
	}

	@Test
	void expiredLobbyClosesAndReleasesMembersEvenWhenJoinTriggersExpiry() {
		String creator = createTestAccount("ExpiredLobbyCreator");
		String guest = createTestAccount("ExpiredLobbyGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		jdbc.update("UPDATE rooms SET expires_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) "
				+ "WHERE id = ?", room.roomId());

		assertThrows(RoomService.RoomExpiredException.class,
				() -> rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken())));

		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND left_at IS NULL",
				Integer.class, room.roomId()));
	}

	@Test
	void readyActionCannotReviveAnExpiredLobby() {
		String creator = createTestAccount("ExpiredReadyCreator");
		RoomDtos.RoomResponse room = rooms.create(creator);
		jdbc.update("UPDATE rooms SET expires_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) "
				+ "WHERE id = ?", room.roomId());

		assertThrows(RoomService.RoomExpiredException.class,
				() -> rooms.setReady(creator, room.roomId(), true));

		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
	}

	@Test
	void matchCannotStartAfterLobbyExpirationBeforeSchedulerRuns() {
		String creator = createTestAccount("ExpiredStartCreator");
		RoomDtos.RoomResponse room = rooms.create(creator);
		jdbc.update("UPDATE rooms SET expires_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) "
				+ "WHERE id = ?", room.roomId());

		assertThrows(IllegalArgumentException.class, () -> matches.start(room.roomId(), creator));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, room.roomId()));
	}

	@Test
	void twoHourMaximumLifetimeClosesRecentlyActiveLobby() {
		String creator = createTestAccount("MaxLifetimeCreator");
		RoomDtos.RoomResponse room = rooms.create(creator);
		jdbc.update("UPDATE rooms SET created_at = TIMESTAMPADD(SECOND, -7201, CURRENT_TIMESTAMP(6)), "
				+ "expires_at = TIMESTAMPADD(MINUTE, 10, CURRENT_TIMESTAMP(6)) WHERE id = ?", room.roomId());

		assertTrue(rooms.processExpiredLobbies().contains(room.roomId()));
		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
	}

	@Test
	void restRoomLeaveCannotBypassActiveMatchLeaveCommand() {
		String creator = createTestAccount("RestLeaveCreator");
		String guest = createTestAccount("RestLeaveGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(creator, room.roomId(), true);
		rooms.setConnected(guest, room.roomId(), true);
		rooms.setReady(creator, room.roomId(), true);
		rooms.setReady(guest, room.roomId(), true);
		MatchDtos.MatchResponse match = matches.start(room.roomId(), creator);

		assertThrows(IllegalStateException.class, () -> rooms.leave(creator, room.roomId()));

		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM room_members "
				+ "WHERE room_id = ? AND account_id = ? AND left_at IS NOT NULL",
				Integer.class, room.roomId(), creator));
		assertEquals("HUMAN", jdbc.queryForObject("SELECT control_mode FROM match_participants "
				+ "WHERE match_id = ? AND account_id = ?", String.class, match.matchId(), creator));
	}

	@Test
	void moderationReportRejectsUnknownTargetAsClientErrorBeforeInsert() {
		String reporter = createTestAccount("ReportOwner");
		String missingTarget = UUID.randomUUID().toString();

		assertThrows(IllegalArgumentException.class,
				() -> moderation.report(reporter, new ModerationService.CreateReportRequest(
						missingTarget, ModerationService.Category.OTHER, null)));

		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM moderation_reports "
				+ "WHERE reporter_account_id = ? AND reported_account_id = ?",
				Integer.class, reporter, missingTarget));
	}

	@Test
	@Transactional
	void ownerProvisioningAndRevocationStoreAuditRows() {
		String account = createTestAccount("AdminAuditTarget");
		jdbc.update("SET @ludo_admin_operator = ?, @ludo_admin_reason = ?",
				"test-owner", "integration test");
		try {
			jdbc.update("INSERT INTO account_roles (account_id, role_code) VALUES (?, 'ADMIN')", account);
			jdbc.update("INSERT INTO admin_role_audit "
							+ "(id, account_id, role_code, action_code, operator_identity, reason) "
							+ "VALUES (?, ?, 'ADMIN', 'GRANTED', @ludo_admin_operator, @ludo_admin_reason)",
					UUID.randomUUID().toString(), account);
			jdbc.update("UPDATE account_roles SET revoked_at = CURRENT_TIMESTAMP(6) "
					+ "WHERE account_id = ? AND role_code = 'ADMIN'", account);
			jdbc.update("INSERT INTO admin_role_audit "
							+ "(id, account_id, role_code, action_code, operator_identity, reason) "
							+ "VALUES (?, ?, 'ADMIN', 'REVOKED', @ludo_admin_operator, @ludo_admin_reason)",
					UUID.randomUUID().toString(), account);

			assertEquals(2, jdbc.queryForObject(
					"SELECT COUNT(*) FROM admin_role_audit WHERE account_id = ?", Integer.class, account));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM admin_role_audit WHERE account_id = ? "
							+ "AND action_code = 'GRANTED' AND operator_identity = 'test-owner'",
					Integer.class, account));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM admin_role_audit WHERE account_id = ? "
							+ "AND action_code = 'REVOKED' AND reason = 'integration test'",
					Integer.class, account));
		} finally {
			jdbc.update("SET @ludo_admin_operator = NULL, @ludo_admin_reason = NULL");
		}
	}

	@Test
	void newGuestPersistsSharedAccountProfileAndRepeatResumesExistingAccount() {
		String deviceId = "guest-persist-" + UUID.randomUUID();
		GuestDtos.GuestCreateRequest request = new GuestDtos.GuestCreateRequest(deviceId, "Guest Persist");

		GuestDtos.SessionResponse first = guestAccounts.createOrResume(request);

		assertNotNull(first.accountId());
		assertEquals(first.accountId(), first.profileId());
		Account account = accounts.findById(first.accountId()).orElseThrow();
		assertEquals(AccountKind.GUEST, account.getKind());
		PlayerProfile profile = profiles.findById(first.accountId()).orElseThrow();
		assertEquals(first.accountId(), profile.getAccountId());
		assertEquals("Guest Persist", profile.getDisplayName());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles p JOIN accounts a ON a.id = p.account_id "
						+ "WHERE p.account_id = ?",
				Integer.class, first.accountId()));

		GuestDtos.SessionResponse resumed = guestAccounts.createOrResume(request);

		assertEquals(first.accountId(), resumed.accountId());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ?", Integer.class, first.accountId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles WHERE account_id = ?", Integer.class, first.accountId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ?", Integer.class, first.accountId()));
	}

	@Test
	void guestEndpointCreatesSessionAndPersistsProfileAgainstMysql() throws Exception {
		String deviceId = "guest-endpoint-" + UUID.randomUUID();

		HttpResponse<String> response = postGuest(deviceId, "Guest Endpoint");

		assertEquals(201, response.statusCode());
		GuestDtos.SessionResponse session =
				objectMapper.readValue(response.body(), GuestDtos.SessionResponse.class);
		assertNotNull(session.accountId());
		assertEquals(session.accountId(), session.profileId());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles p JOIN accounts a ON a.id = p.account_id "
						+ "WHERE p.account_id = ?",
				Integer.class, session.accountId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? "
						+ "AND provider = 'GUEST' AND device_binding_hash = UNHEX(SHA2(?, 256))",
				Integer.class, session.accountId(), deviceId));
	}

	@Test
	void concurrentGuestEndpointRequestsWithSameBindingConvergeOnOneAccount() throws Exception {
		String deviceId = "guest-concurrent-" + UUID.randomUUID();
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			Future<HttpResponse<String>> first = executor.submit(() -> {
				ready.countDown();
				if (!start.await(10, TimeUnit.SECONDS)) {
					throw new IllegalStateException("Guest request start gate timed out");
				}
				return postGuest(deviceId, "Concurrent Guest");
			});
			Future<HttpResponse<String>> second = executor.submit(() -> {
				ready.countDown();
				if (!start.await(10, TimeUnit.SECONDS)) {
					throw new IllegalStateException("Guest request start gate timed out");
				}
				return postGuest(deviceId, "Concurrent Guest");
			});
			assertTrue(ready.await(10, TimeUnit.SECONDS));
			start.countDown();

			HttpResponse<String> firstResponse = first.get(20, TimeUnit.SECONDS);
			HttpResponse<String> secondResponse = second.get(20, TimeUnit.SECONDS);
			assertEquals(201, firstResponse.statusCode());
			assertEquals(201, secondResponse.statusCode());
			GuestDtos.SessionResponse firstSession =
					objectMapper.readValue(firstResponse.body(), GuestDtos.SessionResponse.class);
			GuestDtos.SessionResponse secondSession =
					objectMapper.readValue(secondResponse.body(), GuestDtos.SessionResponse.class);
			assertEquals(firstSession.accountId(), secondSession.accountId());
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM accounts WHERE id = ?", Integer.class, firstSession.accountId()));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM player_profiles WHERE account_id = ?",
					Integer.class, firstSession.accountId()));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM provider_identities WHERE provider = 'GUEST' "
							+ "AND device_binding_hash = UNHEX(SHA2(?, 256))",
					Integer.class, deviceId));
		} finally {
			start.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void concurrentIdenticalRefreshRequestsReturnTheSameRotationResponse() throws Exception {
		GuestDtos.SessionResponse session = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("refresh-race-" + UUID.randomUUID(), "Refresh Racer"));
		String requestId = UUID.randomUUID().toString();
		GuestDtos.RefreshRequest request = new GuestDtos.RefreshRequest(session.refreshToken(), requestId);
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var first = executor.submit(() -> {
				gate.await();
				return guestAccounts.refresh(request);
			});
			var second = executor.submit(() -> {
				gate.await();
				return guestAccounts.refresh(request);
			});
			gate.countDown();
			GuestDtos.SessionResponse firstResponse = first.get(10, TimeUnit.SECONDS);
			GuestDtos.SessionResponse secondResponse = second.get(10, TimeUnit.SECONDS);

			assertEquals(firstResponse, secondResponse);
			assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_refresh_rotations "
					+ "WHERE session_id = ? AND request_id = ?", Integer.class, session.sessionId(), requestId));
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void newRegisteredAccountPersistsSharedAccountProfile() {
		String subject = "registered-persist-" + UUID.randomUUID();

		GuestDtos.SessionResponse response = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, subject, "Registered Player", null);

		assertNotNull(response.accountId());
		assertEquals(response.accountId(), response.profileId());
		Account account = accounts.findById(response.accountId()).orElseThrow();
		assertEquals(AccountKind.REGISTERED, account.getKind());
		PlayerProfile profile = profiles.findById(response.accountId()).orElseThrow();
		assertEquals(response.accountId(), profile.getAccountId());
		assertEquals("Registered Player", profile.getDisplayName());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles p JOIN accounts a ON a.id = p.account_id "
						+ "WHERE p.account_id = ?",
				Integer.class, response.accountId()));
	}

	@Test
	void appleProviderIdentityStoresOnlyEncryptedRefreshTokenAndRefreshesItOnSignIn() {
		String subject = "apple-revocation-" + UUID.randomUUID();
		byte[] initialCiphertext = secretCipher.encrypt("first-refresh-token".getBytes(
				java.nio.charset.StandardCharsets.UTF_8));

		GuestDtos.SessionResponse response = guestAccounts.createProviderSession(
				ProviderType.APPLE, subject, "Apple Player", initialCiphertext);
		byte[] stored = jdbc.queryForObject(
				"SELECT apple_revocation_token_ciphertext FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'APPLE'",
				byte[].class, response.accountId());

		assertNotNull(stored);
		assertTrue(!java.util.Arrays.equals(
				"first-refresh-token".getBytes(java.nio.charset.StandardCharsets.UTF_8), stored));
		assertEquals("first-refresh-token", new String(secretCipher.decrypt(stored),
				java.nio.charset.StandardCharsets.UTF_8));

		byte[] replacementCiphertext = secretCipher.encrypt("replacement-refresh-token".getBytes(
				java.nio.charset.StandardCharsets.UTF_8));
		guestAccounts.createProviderSession(ProviderType.APPLE, subject, null, replacementCiphertext);
		byte[] updated = jdbc.queryForObject(
				"SELECT apple_revocation_token_ciphertext FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'APPLE'",
				byte[].class, response.accountId());
		assertEquals("replacement-refresh-token", new String(secretCipher.decrypt(updated),
				java.nio.charset.StandardCharsets.UTF_8));
	}

	@Test
	void googleUpgradeEndpointPreservesGuestIdentityHistoryRoomAndSession() throws Exception {
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"upgrade-google-" + UUID.randomUUID(), "Upgrade Player"));
		RoomDtos.RoomResponse room = rooms.create(guest.accountId());
		String matchId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO matches (id, room_id, state_version, phase, game_state_json) "
						+ "VALUES (?, ?, 1, 'FINISHED', '{}')",
				matchId, room.roomId());
		jdbc.update("INSERT INTO match_history "
						+ "(match_id, account_id, result, player_colour, duration_seconds, played_at, "
						+ "display_name_snapshot) VALUES (?, ?, 'WIN', 'RED', 120, CURRENT_TIMESTAMP(6), ?)",
				matchId, guest.accountId(), "Upgrade Player");
		jdbc.update("INSERT INTO player_statistics (account_id, played, won, lost) VALUES (?, 1, 1, 0)",
				guest.accountId());
		doReturn(new ProviderIdentityVerifier.VerifiedIdentity(
				"google-upgrade-" + UUID.randomUUID(), null))
				.when(providerIdentityVerifier).verifyGoogle("verified-google-token");

		HttpResponse<String> response = postAuthorizedJson(
				"/api/v1/auth/upgrade/google",
				jwtService.createAccessToken(guest.accountId(), guest.sessionId(), 900),
				"{\"identityToken\":\"verified-google-token\"}");

		assertEquals(200, response.statusCode());
		JsonNode body = objectMapper.readTree(response.body());
		assertEquals("LINKED", body.path("status").asText());
		assertEquals(guest.accountId(), body.path("accountId").asText());
		assertEquals(guest.accountId(), body.path("profileId").asText());
		assertEquals(AccountKind.REGISTERED, accounts.findById(guest.accountId()).orElseThrow().getKind());
		assertEquals("Upgrade Player", profiles.findById(guest.accountId()).orElseThrow().getDisplayName());
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles WHERE account_id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM match_history "
						+ "WHERE match_id = ? AND account_id = ?",
				Integer.class, matchId, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT played FROM player_statistics WHERE account_id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM room_members "
						+ "WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				Integer.class, room.roomId(), guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ?",
				Integer.class, guest.sessionId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'GOOGLE'",
				Integer.class, guest.accountId()));
	}

	@Test
	void appleUpgradeEndpointRetainsTheGuestAccountAndStoresOnlyEncryptedRevocationToken() throws Exception {
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"upgrade-apple-" + UUID.randomUUID(), "Apple Upgrade"));
		byte[] encrypted = secretCipher.encrypt("apple-upgrade-refresh".getBytes(
				java.nio.charset.StandardCharsets.UTF_8));
		doReturn(new ProviderIdentityVerifier.VerifiedIdentity(
				"apple-upgrade-" + UUID.randomUUID(), encrypted))
				.when(providerIdentityVerifier).verifyApple("verified-apple-token", "ios", "apple-code", null);

		HttpResponse<String> response = postAuthorizedJson(
				"/api/v1/auth/upgrade/apple",
				jwtService.createAccessToken(guest.accountId(), guest.sessionId(), 900),
				"{\"identityToken\":\"verified-apple-token\",\"platform\":\"ios\","
						+ "\"appleAuthorizationCode\":\"apple-code\"}");

		assertEquals(200, response.statusCode());
		assertEquals(guest.accountId(), objectMapper.readTree(response.body()).path("accountId").asText());
		assertEquals(AccountKind.REGISTERED, accounts.findById(guest.accountId()).orElseThrow().getKind());
		byte[] stored = jdbc.queryForObject(
				"SELECT apple_revocation_token_ciphertext FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'APPLE'",
				byte[].class, guest.accountId());
		assertEquals("apple-upgrade-refresh", new String(
				secretCipher.decrypt(stored), java.nio.charset.StandardCharsets.UTF_8));
		assertNotEquals("apple-upgrade-refresh".getBytes(java.nio.charset.StandardCharsets.UTF_8), stored);
	}

	@Test
	void upgradeRejectsMalformedProviderIdentityTokenWithoutChangingGuest() throws Exception {
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"upgrade-invalid-provider-" + UUID.randomUUID(), "Invalid Provider"));

		HttpResponse<String> response = postAuthorizedJson(
				"/api/v1/auth/upgrade/google",
				jwtService.createAccessToken(guest.accountId(), guest.sessionId(), 900),
				"{\"identityToken\":\"not-a-provider-jwt\"}");

		assertEquals(401, response.statusCode());
		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM provider_identities "
				+ "WHERE account_id = ? AND provider = 'GOOGLE'", Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ?",
				Integer.class, guest.sessionId()));
	}

	@Test
	void providerConflictReturnsAConfirmationChallengeWithoutSwitchingOrDisclosingTarget() throws Exception {
		String subject = "switch-target-" + UUID.randomUUID();
		GuestDtos.SessionResponse target = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, subject, "Target Player", null);
		int targetSessionCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?", Integer.class, target.accountId());
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-conflict-" + UUID.randomUUID(), "Switch Guest"));
		doReturn(new ProviderIdentityVerifier.VerifiedIdentity(subject, null))
				.when(providerIdentityVerifier).verifyGoogle("verified-conflict-token");

		HttpResponse<String> response = postAuthorizedJson(
				"/api/v1/auth/upgrade/google",
				jwtService.createAccessToken(guest.accountId(), guest.sessionId(), 900),
				"{\"identityToken\":\"verified-conflict-token\"}");

		assertEquals(409, response.statusCode());
		JsonNode body = objectMapper.readTree(response.body());
		assertEquals("PROVIDER_ACCOUNT_CONFLICT", body.path("code").asText());
		assertTrue(body.path("confirmationToken").asText().length() >= 40);
		assertTrue(body.path("expiresAt").isTextual());
		assertTrue(body.path("warning").asText().contains("will not carry"));
		assertTrue(!body.has("targetAccountId"));
		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles WHERE account_id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ?",
				Integer.class, guest.sessionId()));
		assertEquals(target.accountId(), jdbc.queryForObject("SELECT target_account_id "
				+ "FROM account_switch_requests WHERE guest_account_id = ? AND status = 'OPEN'",
				String.class, guest.accountId()));
		assertEquals(targetSessionCount, jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?", Integer.class, target.accountId()));
	}

	@Test
	void confirmedSwitchEndpointRequiresFreshProviderProofAndDeletesOnlyGuestAfterSuccess() throws Exception {
		String subject = "switch-complete-" + UUID.randomUUID();
		GuestDtos.SessionResponse target = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, subject, "Switch Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-complete-" + UUID.randomUUID(), "Switch Old"));
		RoomDtos.RoomResponse oldRoom = rooms.create(guest.accountId());
		jdbc.update("UPDATE rooms SET status = 'CLOSED' WHERE id = ?", oldRoom.roomId());
		jdbc.update("UPDATE room_members SET left_at = CURRENT_TIMESTAMP(6) "
				+ "WHERE room_id = ? AND account_id = ?", oldRoom.roomId(), guest.accountId());
		String oldMatchId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO matches (id, room_id, state_version, phase, game_state_json) "
						+ "VALUES (?, ?, 1, 'FINISHED', '{}')",
				oldMatchId, oldRoom.roomId());
		jdbc.update("INSERT INTO match_history "
						+ "(match_id, account_id, result, player_colour, duration_seconds, played_at, "
						+ "display_name_snapshot) VALUES (?, ?, 'WIN', 'RED', 120, CURRENT_TIMESTAMP(6), ?)",
				oldMatchId, guest.accountId(), "Switch Old");
		AccountUpgradeService.SwitchConfirmationRequired pending = initiateSwitch(guest, ProviderType.GOOGLE, subject);
		doReturn(new ProviderIdentityVerifier.VerifiedIdentity(subject, null))
				.when(providerIdentityVerifier).verifyGoogle("fresh-target-proof");

		HttpResponse<String> response = postAuthorizedJson(
				"/api/v1/auth/account-switch/confirm/google",
				jwtService.createAccessToken(guest.accountId(), guest.sessionId(), 900),
				objectMapper.writeValueAsString(Map.of(
						"confirmationToken", pending.confirmationToken(),
						"identityToken", "fresh-target-proof",
						"confirmed", true)));

		assertEquals(200, response.statusCode());
		GuestDtos.SessionResponse switched = objectMapper.readValue(response.body(), GuestDtos.SessionResponse.class);
		assertEquals(target.accountId(), switched.accountId());
		assertNotEquals(guest.accountId(), switched.accountId());
		assertNotNull(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt());
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles WHERE account_id = ?",
				Integer.class, guest.accountId()));
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM match_history WHERE match_id = ? "
						+ "AND account_id IS NULL AND deidentified = TRUE AND display_name_snapshot = 'Deleted player'",
				Integer.class, oldMatchId));
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM match_history WHERE account_id = ?",
				Integer.class, target.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ? "
						+ "AND account_id = ? AND revoked_at IS NULL",
				Integer.class, switched.sessionId(), target.accountId()));
		assertThrows(AccountLifecycleException.class, () -> accountUpgrades.confirm(
				guest.accountId(), guest.sessionId(), pending.confirmationToken(),
				ProviderType.GOOGLE, subject, null, true));
	}

	@Test
	void confirmedAppleSwitchRequiresFreshAppleAuthorizationAndReturnsTargetSession() throws Exception {
		String subject = "apple-switch-target-" + UUID.randomUUID();
		byte[] initialCiphertext = secretCipher.encrypt("initial-apple-refresh".getBytes(
				java.nio.charset.StandardCharsets.UTF_8));
		GuestDtos.SessionResponse target = guestAccounts.createProviderSession(
				ProviderType.APPLE, subject, "Apple Switch Target", initialCiphertext);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"apple-switch-" + UUID.randomUUID(), "Apple Switch Guest"));
		AccountUpgradeService.SwitchConfirmationRequired pending =
				initiateSwitch(guest, ProviderType.APPLE, subject);
		byte[] replacementCiphertext = secretCipher.encrypt("replacement-apple-refresh".getBytes(
				java.nio.charset.StandardCharsets.UTF_8));
		doReturn(new ProviderIdentityVerifier.VerifiedIdentity(subject, replacementCiphertext))
				.when(providerIdentityVerifier).verifyApple(
						"fresh-apple-proof", "ios", "fresh-authorization-code", "switch-nonce");

		HttpResponse<String> response = postAuthorizedJson(
				"/api/v1/auth/account-switch/confirm/apple",
				jwtService.createAccessToken(guest.accountId(), guest.sessionId(), 900),
				objectMapper.writeValueAsString(Map.of(
						"confirmationToken", pending.confirmationToken(),
						"identityToken", "fresh-apple-proof",
						"platform", "ios",
						"appleAuthorizationCode", "fresh-authorization-code",
						"nonce", "switch-nonce",
						"confirmed", true)));

		assertEquals(200, response.statusCode());
		GuestDtos.SessionResponse switched = objectMapper.readValue(response.body(), GuestDtos.SessionResponse.class);
		assertEquals(target.accountId(), switched.accountId());
		byte[] updatedCiphertext = jdbc.queryForObject(
				"SELECT apple_revocation_token_ciphertext FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'APPLE'",
				byte[].class, target.accountId());
		assertEquals("replacement-apple-refresh", new String(
				secretCipher.decrypt(updatedCiphertext), java.nio.charset.StandardCharsets.UTF_8));
	}

	@Test
	void wrongProviderProofAndCancellationKeepTheGuestAccountAndSession() {
		String subject = "switch-proof-" + UUID.randomUUID();
		guestAccounts.createProviderSession(ProviderType.GOOGLE, subject, "Proof Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-proof-" + UUID.randomUUID(), "Proof Guest"));
		AccountUpgradeService.SwitchConfirmationRequired pending = initiateSwitch(guest, ProviderType.GOOGLE, subject);

		AccountLifecycleException wrongProof = assertThrows(AccountLifecycleException.class,
				() -> accountUpgrades.confirm(
						guest.accountId(), guest.sessionId(), pending.confirmationToken(),
						ProviderType.GOOGLE, "different-provider-subject", null, true));
		assertEquals("SWITCH_IDENTITY_MISMATCH", wrongProof.getCode());
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM account_switch_requests "
						+ "WHERE guest_account_id = ? AND status = 'OPEN'",
				Integer.class, guest.accountId()));

		accountUpgrades.cancel(guest.accountId(), guest.sessionId());
		AccountLifecycleException replay = assertThrows(AccountLifecycleException.class,
				() -> accountUpgrades.confirm(
						guest.accountId(), guest.sessionId(), pending.confirmationToken(),
						ProviderType.GOOGLE, subject, null, true));
		assertEquals("SWITCH_TOKEN_INVALID", replay.getCode());
		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ?",
				Integer.class, guest.sessionId()));
	}

	@Test
	void expiredSwitchConfirmationIsSingleUseAndPreservesGuest() {
		String subject = "switch-expired-" + UUID.randomUUID();
		guestAccounts.createProviderSession(ProviderType.GOOGLE, subject, "Expired Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-expired-" + UUID.randomUUID(), "Expired Guest"));
		AccountUpgradeService.SwitchConfirmationRequired pending = initiateSwitch(guest, ProviderType.GOOGLE, subject);
		jdbc.update("UPDATE account_switch_requests SET expires_at = "
				+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE guest_account_id = ?",
				guest.accountId());

		AccountUpgradeService.CompletionOutcome expired = accountUpgrades.confirm(
				guest.accountId(), guest.sessionId(), pending.confirmationToken(),
				ProviderType.GOOGLE, subject, null, true);

		assertTrue(expired instanceof AccountUpgradeService.ConfirmationExpired);
		assertEquals("EXPIRED", jdbc.queryForObject("SELECT status FROM account_switch_requests "
				+ "WHERE guest_account_id = ?", String.class, guest.accountId()));
		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ?",
				Integer.class, guest.sessionId()));
	}

	@Test
	void switchTransactionRollbackRestoresGuestAndDoesNotLeaveTargetSessionOrConsumeChallenge() {
		String subject = "switch-rollback-" + UUID.randomUUID();
		GuestDtos.SessionResponse target = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, subject, "Rollback Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-rollback-" + UUID.randomUUID(), "Rollback Guest"));
		AccountUpgradeService.SwitchConfirmationRequired pending = initiateSwitch(guest, ProviderType.GOOGLE, subject);
		int targetSessionsBefore = jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?", Integer.class, target.accountId());
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);

		assertThrows(IllegalStateException.class, () -> transaction.execute(status -> {
			accountUpgrades.confirm(
					guest.accountId(), guest.sessionId(), pending.confirmationToken(),
					ProviderType.GOOGLE, subject, null, true);
			throw new IllegalStateException("test rollback");
		}));

		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles WHERE account_id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE id = ?",
				Integer.class, guest.sessionId()));
		assertEquals(targetSessionsBefore, jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?", Integer.class, target.accountId()));
		assertEquals("OPEN", jdbc.queryForObject("SELECT status FROM account_switch_requests "
				+ "WHERE guest_account_id = ?", String.class, guest.accountId()));
	}

	@Test
	void concurrentGuestUpgradeRequestsCreateExactlyOneProviderLink() throws Exception {
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"upgrade-race-" + UUID.randomUUID(), "Upgrade Race"));
		String subject = "upgrade-race-subject-" + UUID.randomUUID();
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			Future<AccountUpgradeService.UpgradeOutcome> first = executor.submit(() -> {
				gate.await();
				return accountUpgrades.upgrade(
						guest.accountId(), guest.sessionId(), ProviderType.GOOGLE, subject, null);
			});
			Future<AccountUpgradeService.UpgradeOutcome> second = executor.submit(() -> {
				gate.await();
				return accountUpgrades.upgrade(
						guest.accountId(), guest.sessionId(), ProviderType.GOOGLE, subject, null);
			});
			gate.countDown();
			assertTrue(first.get(15, TimeUnit.SECONDS) instanceof AccountUpgradeService.UpgradeResponse);
			assertTrue(second.get(15, TimeUnit.SECONDS) instanceof AccountUpgradeService.UpgradeResponse);
		} finally {
			executor.shutdownNow();
		}
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM provider_identities "
						+ "WHERE account_id = ? AND provider = 'GOOGLE' AND provider_subject = ?",
				Integer.class, guest.accountId(), subject));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?",
				Integer.class, guest.accountId()));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles WHERE account_id = ?",
				Integer.class, guest.accountId()));
	}

	@Test
	void concurrentSwitchConfirmationsConsumeTheChallengeAndDeleteGuestOnce() throws Exception {
		String subject = "switch-race-" + UUID.randomUUID();
		GuestDtos.SessionResponse target = guestAccounts.createProviderSession(
				ProviderType.GOOGLE, subject, "Concurrent Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-race-" + UUID.randomUUID(), "Concurrent Guest"));
		AccountUpgradeService.SwitchConfirmationRequired pending = initiateSwitch(guest, ProviderType.GOOGLE, subject);
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> first = executor.submit(() -> tryConfirmSwitch(gate, guest, pending, subject));
			Future<Boolean> second = executor.submit(() -> tryConfirmSwitch(gate, guest, pending, subject));
			gate.countDown();
			assertEquals(1, (first.get(20, TimeUnit.SECONDS) ? 1 : 0)
					+ (second.get(20, TimeUnit.SECONDS) ? 1 : 0));
		} finally {
			executor.shutdownNow();
		}
		assertNotNull(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt());
		assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?",
				Integer.class, target.accountId()));
	}

	@Test
	void accountSwitchIsBlockedWhileGuestIsAssignedToAnActiveMatch() {
		String subject = "switch-active-match-" + UUID.randomUUID();
		guestAccounts.createProviderSession(ProviderType.GOOGLE, subject, "Match Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-active-match-" + UUID.randomUUID(), "Match Guest"));
		String opponent = createTestAccount("Match Opponent");
		RoomDtos.RoomResponse room = rooms.create(guest.accountId());
		rooms.join(opponent, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(guest.accountId(), room.roomId(), true);
		rooms.setConnected(opponent, room.roomId(), true);
		rooms.setReady(guest.accountId(), room.roomId(), true);
		rooms.setReady(opponent, room.roomId(), true);
		matches.start(room.roomId(), guest.accountId());

		AccountLifecycleException blocked = assertThrows(AccountLifecycleException.class,
				() -> accountUpgrades.upgrade(
						guest.accountId(), guest.sessionId(), ProviderType.GOOGLE, subject, null));

		assertEquals("ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME", blocked.getCode());
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM account_switch_requests "
				+ "WHERE guest_account_id = ?", Integer.class, guest.accountId()));
		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
	}

	@Test
	void accountSwitchIsBlockedInWaitingRoomAndAfterMatchUntilRoomMembershipEnds() {
		String subject = "switch-room-block-" + UUID.randomUUID();
		guestAccounts.createProviderSession(ProviderType.GOOGLE, subject, "Room Target", null);
		GuestDtos.SessionResponse guest = guestAccounts.createOrResume(new GuestDtos.GuestCreateRequest(
				"switch-room-block-" + UUID.randomUUID(), "Room Guest"));
		RoomDtos.RoomResponse room = rooms.create(guest.accountId());

		AccountLifecycleException waitingRoom = assertThrows(AccountLifecycleException.class,
				() -> accountUpgrades.upgrade(
						guest.accountId(), guest.sessionId(), ProviderType.GOOGLE, subject, null));
		assertEquals("ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME", waitingRoom.getCode());

		jdbc.update("UPDATE rooms SET status = 'IN_MATCH' WHERE id = ?", room.roomId());
		String completedMatchId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO matches (id, room_id, state_version, phase, game_state_json) "
						+ "VALUES (?, ?, 1, 'ABANDONED', '{}')",
				completedMatchId, room.roomId());
		AccountLifecycleException stillAssigned = assertThrows(AccountLifecycleException.class,
				() -> accountUpgrades.upgrade(
						guest.accountId(), guest.sessionId(), ProviderType.GOOGLE, subject, null));
		assertEquals("ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME", stillAssigned.getCode());
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM account_switch_requests "
				+ "WHERE guest_account_id = ?", Integer.class, guest.accountId()));
		assertTrue(accounts.findById(guest.accountId()).orElseThrow().getDeletedAt() == null);
	}

	@Test
	void guestDeletionCodeIsHashedSingleUseAndRemovesAccountSignInData() throws Exception {
		GuestDtos.SessionResponse session = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("delete-code-" + UUID.randomUUID(), "Delete Code Player"));
		String verificationCode = UUID.randomUUID().toString();

		accountDeletions.registerGuestVerificationCode(session.accountId(), verificationCode);
		byte[] expectedHash = java.security.MessageDigest.getInstance("SHA-256")
				.digest(verificationCode.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM account_deletion_codes "
				+ "WHERE account_id = ? AND verification_code_hash = ?",
				Integer.class, session.accountId(), expectedHash));
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM account_deletion_codes "
				+ "WHERE account_id = ? AND verification_code_hash = ?",
				Integer.class, session.accountId(),
				verificationCode.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		assertEquals(false, accountDeletions.deleteGuestByVerificationCode(UUID.randomUUID().toString()));

		assertTrue(accountDeletions.deleteGuestByVerificationCode(verificationCode));
		assertEquals(false, accountDeletions.deleteGuestByVerificationCode(verificationCode));
		assertNotNull(accounts.findById(session.accountId()).orElseThrow().getDeletedAt());
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles WHERE account_id = ?", Integer.class, session.accountId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ?", Integer.class, session.accountId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?", Integer.class, session.accountId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM account_deletion_codes WHERE account_id = ?", Integer.class, session.accountId()));
	}

	@Test
	void expiredGuestDeletionCodeCannotDeleteAccount() {
		GuestDtos.SessionResponse session = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("delete-expired-" + UUID.randomUUID(), "Expired Delete"));
		String verificationCode = UUID.randomUUID().toString();
		accountDeletions.registerGuestVerificationCode(session.accountId(), verificationCode);
		jdbc.update("UPDATE account_deletion_codes SET expires_at = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE account_id = ?",
				session.accountId());

		assertEquals(false, accountDeletions.deleteGuestByVerificationCode(verificationCode));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ? AND deleted_at IS NULL",
				Integer.class, session.accountId()));
	}

	@Test
	void concurrentGuestDeletionCodeSubmissionsDeleteOnlyOnce() throws Exception {
		GuestDtos.SessionResponse session = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("delete-race-" + UUID.randomUUID(), "Delete Race"));
		String verificationCode = UUID.randomUUID().toString();
		accountDeletions.registerGuestVerificationCode(session.accountId(), verificationCode);
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var first = executor.submit(() -> {
				gate.await();
				return accountDeletions.deleteGuestByVerificationCode(verificationCode);
			});
			var second = executor.submit(() -> {
				gate.await();
				return accountDeletions.deleteGuestByVerificationCode(verificationCode);
			});
			gate.countDown();
			boolean firstResult = first.get(10, TimeUnit.SECONDS);
			boolean secondResult = second.get(10, TimeUnit.SECONDS);

			assertEquals(1, (firstResult ? 1 : 0) + (secondResult ? 1 : 0));
			assertNotNull(accounts.findById(session.accountId()).orElseThrow().getDeletedAt());
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void publicDeletionPageAcceptsOnlyTheCodeWhileCodeRegistrationRequiresAuthentication()
			throws Exception {
		HttpClient client = HttpClient.newHttpClient();
		HttpResponse<String> page = client.send(
				HttpRequest.newBuilder(URI.create(
						"http://localhost:" + port + "/api/v1/web/account-deletion")).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("one-time verification code"));

		HttpResponse<String> invalidCode = client.send(
				HttpRequest.newBuilder(URI.create(
								"http://localhost:" + port + "/api/v1/web/account-deletion"))
						.header("Content-Type", "application/x-www-form-urlencoded")
						.POST(HttpRequest.BodyPublishers.ofString("code=invalid"))
						.build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(200, invalidCode.statusCode());
		assertTrue(invalidCode.body().contains("If the supplied code was valid"));

		HttpResponse<String> unauthenticatedRegistration = client.send(
				HttpRequest.newBuilder(URI.create(
								"http://localhost:" + port + "/api/v1/account-deletion/verification-code"))
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString("{\"code\":\""
								+ UUID.randomUUID() + "\"}"))
						.build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(401, unauthenticatedRegistration.statusCode());

		HttpResponse<String> unconfiguredApple = client.send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/apple"))
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString(
								"{\"identityToken\":\"invalid\",\"platform\":\"ios\","
										+ "\"appleAuthorizationCode\":\"authorization-code\"}"))
						.build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(503, unconfiguredApple.statusCode());
	}

	@Test
	void deletingLobbyCreatorTransfersOwnershipAndDeidentifiesCompletedMatchHistory() {
		String creator = createTestAccount("DeleteCreator");
		String guest = createTestAccount("DeleteGuest");
		RoomDtos.RoomResponse lobby = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(lobby.code(), lobby.invitationToken()));
		rooms.setConnected(guest, lobby.roomId(), true);

		accountDeletions.deleteAuthenticatedAccount(creator);

		assertEquals(guest, jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, lobby.roomId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				Integer.class, lobby.roomId(), creator));

		CompletedMatch completed = createCompletedMatch();
		String deletedName = jdbc.queryForObject(
				"SELECT display_name FROM player_profiles WHERE account_id = ?",
				String.class, completed.creatorAccountId());
		accountDeletions.deleteAuthenticatedAccount(completed.creatorAccountId());

		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_history WHERE match_id = ? AND account_id IS NULL "
						+ "AND deidentified = TRUE AND display_name_snapshot = 'Deleted player'",
				Integer.class, completed.matchId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants WHERE match_id = ? AND account_id IS NULL "
						+ "AND display_name_snapshot = 'Deleted player'",
				Integer.class, completed.matchId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_events WHERE match_id = ? AND "
						+ "LOCATE(?, CAST(payload_json AS CHAR)) > 0",
				Integer.class, completed.matchId(), completed.creatorAccountId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_events WHERE match_id = ? AND "
						+ "LOCATE(?, CAST(payload_json AS CHAR)) > 0",
				Integer.class, completed.matchId(), deletedName));
		assertEquals("Deleted player", playerHistory.history(completed.guestAccountId()).stream()
				.filter(history -> history.matchId().equals(completed.matchId()))
				.findFirst().orElseThrow().opponents().getFirst().displayName());
	}

	@Test
	void deletingPlayerDuringActiveMatchUsesDeliberateLeaveAndPreservesBotSeat() {
		String creator = createTestAccount("DeleteActiveCreator");
		String guest = createTestAccount("DeleteActiveGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		for (String account : List.of(creator, guest)) {
			rooms.setConnected(account, room.roomId(), true);
			rooms.setReady(account, room.roomId(), true);
		}
		MatchDtos.MatchResponse match = matches.start(room.roomId(), creator);

		accountDeletions.deleteAuthenticatedAccount(creator);

		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM match_participants "
				+ "WHERE match_id = ? AND account_id = ? AND control_mode = 'BOT' AND deliberately_left = TRUE",
				Integer.class, match.matchId(), creator));
		assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM room_members "
				+ "WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				Integer.class, room.roomId(), creator));
		assertTrue(matches.latestSnapshotForRoom(room.roomId()).state().contains("Deleted player"));
	}

	@Test
	void realtimeTicketIsBoundToMemberSessionAndConsumedOnlyOnce() {
		String account = createTestAccount("SocketPlayer");
		String sessionId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO auth_sessions (id, account_id, refresh_token_hash) VALUES (?, ?, ?)",
				sessionId, account, randomHash());
		RoomDtos.RoomResponse room = rooms.create(account);

		RealtimeTicketService.TicketResponse issued =
				realtimeTickets.issue(account, sessionId, room.roomId());
		RealtimeTicketService.TicketIdentity consumed = realtimeTickets.consume(issued.ticket());
		assertEquals(account, consumed.accountId());
		assertEquals(sessionId, consumed.sessionId());
		assertEquals(room.roomId(), consumed.roomId());
		org.junit.jupiter.api.Assertions.assertThrows(
				IllegalArgumentException.class, () -> realtimeTickets.consume(issued.ticket()));
	}

	@Test
	void websocketRequiresSingleUseRoomBoundTicketAndRejectsOtherRoomCommands() throws Exception {
		String account = createTestAccount("RealtimePlayer");
		String guest = createTestAccount("RealtimeGuest");
		String sessionId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO auth_sessions (id, account_id, refresh_token_hash) VALUES (?, ?, ?)",
				sessionId, account, randomHash());
		RoomDtos.RoomResponse room = rooms.create(account);
		String guestSessionId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO auth_sessions (id, account_id, refresh_token_hash) VALUES (?, ?, ?)",
				guestSessionId, guest, randomHash());
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		String ticket = requestTicket(account, sessionId, room.roomId());
		String guestTicket = requestTicket(guest, guestSessionId, room.roomId());

		CapturingSocketListener accepted = new CapturingSocketListener();
		WebSocket socket = openSocket(accepted);
		socket.sendText("{\"type\":\"authenticate\",\"ticket\":\"" + ticket + "\"}", true).get();
		JsonNode roomSnapshot = objectMapper.readTree(accepted.messages.poll(5, TimeUnit.SECONDS));
		assertEquals("ROOM_SNAPSHOT", roomSnapshot.path("event").asText());

		CapturingSocketListener secondPlayer = new CapturingSocketListener();
		WebSocket guestSocket = openSocket(secondPlayer);
		guestSocket.sendText("{\"type\":\"authenticate\",\"ticket\":\"" + guestTicket + "\"}", true).get();
		assertEquals("ROOM_SNAPSHOT",
				objectMapper.readTree(secondPlayer.messages.poll(5, TimeUnit.SECONDS)).path("event").asText());
		assertEquals("PLAYER_CONNECTED",
				objectMapper.readTree(accepted.messages.poll(5, TimeUnit.SECONDS)).path("event").asText());

		String otherRoom = UUID.randomUUID().toString();
		socket.sendText("{\"type\":\"command\",\"commandId\":\"" + UUID.randomUUID()
				+ "\",\"stateVersion\":0,\"roomId\":\"" + otherRoom
				+ "\",\"command\":\"JOIN_ROOM\"}", true).get();
		JsonNode rejected = objectMapper.readTree(accepted.messages.poll(5, TimeUnit.SECONDS));
		assertEquals("COMMAND_REJECTED", rejected.path("event").asText());
		assertEquals("ROOM_NOT_AUTHORIZED", rejected.path("code").asText());

		CapturingSocketListener replay = new CapturingSocketListener();
		WebSocket replayed = openSocket(replay);
		replayed.sendText("{\"type\":\"authenticate\",\"ticket\":\"" + ticket + "\"}", true).get();
		assertEquals(1008, replay.closeCodes.poll(5, TimeUnit.SECONDS));
		socket.sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get();
		guestSocket.sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get();
		accepted.closeCodes.poll(5, TimeUnit.SECONDS);
		secondPlayer.closeCodes.poll(5, TimeUnit.SECONDS);
	}

	@Test
	void revokedSessionLosesWebSocketCommandAuthorityImmediately() throws Exception {
		String account = createTestAccount("RevokedSocketPlayer");
		RoomDtos.RoomResponse room = rooms.create(account);
		ConnectedSocket connection = openAuthenticatedSocket(account, room.roomId(), "1.2.3");
		try {
			jdbc.update("UPDATE auth_sessions SET revoked_at = CURRENT_TIMESTAMP(6) WHERE id = ?",
					connection.sessionId());
			connection.socket().sendText("{\"type\":\"command\",\"commandId\":\""
					+ UUID.randomUUID() + "\",\"stateVersion\":0,\"roomId\":\"" + room.roomId()
					+ "\",\"command\":\"JOIN_ROOM\"}", true).get(5, TimeUnit.SECONDS);

			assertEquals(1008, connection.listener().closeCodes.poll(5, TimeUnit.SECONDS));
		} finally {
			if (!connection.socket().isOutputClosed()) {
				connection.socket().sendClose(WebSocket.NORMAL_CLOSURE, "test complete")
						.get(5, TimeUnit.SECONDS);
			}
		}
	}

	@Test
	void matchStartUsesRoomMembershipAndConcurrentCommandsCannotBothCommit() throws Exception {
		String creator = createTestAccount("Creator");
		String guest = createTestAccount("Guest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		for (String account : List.of(creator, guest)) {
			rooms.setConnected(account, room.roomId(), true);
			rooms.setReady(account, room.roomId(), true);
		}

		MatchDtos.MatchResponse match = matches.start(room.roomId(), creator);
		String currentPlayer = jdbc.queryForObject(
				"SELECT current_player_id FROM matches WHERE id = ?", String.class, match.matchId());
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> first = executor.submit(() -> tryRoll(gate, currentPlayer, match.matchId()));
			Future<Boolean> second = executor.submit(() -> tryRoll(gate, currentPlayer, match.matchId()));
			gate.countDown();
			assertEquals(1, List.of(first.get(), second.get()).stream().filter(Boolean::booleanValue).count());
		} finally {
			executor.shutdownNow();
		}
		jdbc.update("UPDATE matches SET turn_deadline_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) "
				+ "WHERE id = ?", match.matchId());
		timerScheduler.processExpiredTimers();
		assertEquals(3L, jdbc.queryForObject(
				"SELECT state_version FROM matches WHERE id = ?", Long.class, match.matchId()));
		assertEquals(3, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_events WHERE match_id = ?", Integer.class, match.matchId()));
	}

	@Test
	void disconnectedSeatIsTakenOverAfterGraceAndCanReclaimUntilItLeaves() {
		String creator = createTestAccount("ReclaimCreator");
		String guest = createTestAccount("ReclaimGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		for (String account : List.of(creator, guest)) {
			rooms.setConnected(account, room.roomId(), true);
			rooms.setReady(account, room.roomId(), true);
		}
		MatchDtos.MatchResponse match = matches.start(room.roomId(), creator);

		matches.markDisconnected(room.roomId(), creator);
		jdbc.update("UPDATE match_participants SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) "
						+ "WHERE match_id = ? AND account_id = ?",
				match.matchId(), creator);
		timerScheduler.processExpiredTimers();
		assertEquals("BOT", jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ?",
				String.class, match.matchId(), creator));

		matches.reclaim(room.roomId(), creator);
		assertEquals("HUMAN", jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ?",
				String.class, match.matchId(), creator));
		matches.leaveMatch(room.roomId(), creator);
		org.junit.jupiter.api.Assertions.assertThrows(
				IllegalArgumentException.class, () -> matches.reclaim(room.roomId(), creator));
		MatchDtos.MatchResponse abandoned = matches.leaveMatch(room.roomId(), guest);
		assertEquals("ABANDONED", abandoned.phase());
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_history WHERE match_id = ?", Integer.class, match.matchId()));
	}

	@Test
	void disconnectedMatchPausesForAbandonmentAndPersistsNoResult() {
		String creator = createTestAccount("AbandonCreator");
		String guest = createTestAccount("AbandonGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		for (String account : List.of(creator, guest)) {
			rooms.setConnected(account, room.roomId(), true);
			rooms.setReady(account, room.roomId(), true);
		}
		MatchDtos.MatchResponse match = matches.start(room.roomId(), creator);

		matches.markDisconnected(room.roomId(), creator);
		matches.markDisconnected(room.roomId(), guest);
		jdbc.update("UPDATE match_participants SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) WHERE match_id = ?",
				match.matchId());
		timerScheduler.processExpiredTimers();
		assertEquals(null, jdbc.queryForObject(
				"SELECT turn_deadline_at FROM matches WHERE id = ?", java.sql.Timestamp.class, match.matchId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE id = ? AND abandonment_deadline_at IS NOT NULL",
				Integer.class, match.matchId()));

		jdbc.update("UPDATE matches SET abandonment_deadline_at = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				match.matchId());
		matches.updateAbandonmentCountdowns();
		assertEquals("ABANDONED", jdbc.queryForObject(
				"SELECT phase FROM matches WHERE id = ?", String.class, match.matchId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_history WHERE match_id = ?", Integer.class, match.matchId()));
	}

	@Test
	void disconnectedLobbyCreatorTransfersToEarliestConnectedMemberAfterGrace() {
		String creator = createTestAccount("TransferCreator");
		String earliest = createTestAccount("TransferEarliest");
		String later = createTestAccount("TransferLater");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(earliest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.join(later, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(creator, room.roomId(), true);
		rooms.setConnected(earliest, room.roomId(), true);
		rooms.setConnected(later, room.roomId(), true);
		jdbc.update("UPDATE room_members SET joined_at = TIMESTAMPADD(SECOND, -10, CURRENT_TIMESTAMP(6)) "
				+ "WHERE room_id = ? AND account_id = ?", room.roomId(), earliest);
		jdbc.update("UPDATE room_members SET joined_at = TIMESTAMPADD(SECOND, -5, CURRENT_TIMESTAMP(6)) "
				+ "WHERE room_id = ? AND account_id = ?", room.roomId(), later);
		rooms.setConnected(creator, room.roomId(), false);
		jdbc.update("UPDATE room_members SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) "
						+ "WHERE room_id = ? AND account_id = ?",
				room.roomId(), creator);

		roomLifecycleScheduler.processCreatorDisconnects();

		assertEquals(earliest, jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals("LOBBY", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? "
						+ "AND connected = FALSE AND disconnected_at IS NOT NULL",
				Integer.class, room.roomId(), creator));
	}

	@Test
	void creatorReconnectWithinGraceCancelsPendingOwnershipTransfer() {
		String creator = createTestAccount("ReconnectCreator");
		String guest = createTestAccount("ReconnectGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(creator, room.roomId(), true);
		rooms.setConnected(guest, room.roomId(), true);
		rooms.setConnected(creator, room.roomId(), false);
		jdbc.update("UPDATE room_members SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) "
						+ "WHERE room_id = ? AND account_id = ?",
				room.roomId(), creator);

		rooms.setConnected(creator, room.roomId(), true);
		roomLifecycleScheduler.processCreatorDisconnects();

		assertEquals(creator, jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? "
						+ "AND connected = TRUE AND disconnected_at IS NULL",
				Integer.class, room.roomId(), creator));
	}

	@Test
	void creatorRemainsOwnerBeforeFullDisconnectGraceElapses() {
		String creator = createTestAccount("GraceCreator");
		String guest = createTestAccount("GraceGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(creator, room.roomId(), true);
		rooms.setConnected(guest, room.roomId(), true);
		rooms.setConnected(creator, room.roomId(), false);
		jdbc.update("UPDATE room_members SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -59, CURRENT_TIMESTAMP(6)) "
						+ "WHERE room_id = ? AND account_id = ?",
				room.roomId(), creator);

		roomLifecycleScheduler.processCreatorDisconnects();

		assertEquals(creator, jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals("LOBBY", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
	}

	@Test
	void disconnectedCreatorClosesLobbyWhenNoConnectedMemberCanTakeOwnership() {
		String creator = createTestAccount("NoTransferCreator");
		String guest = createTestAccount("NoTransferGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(creator, room.roomId(), true);
		rooms.setConnected(creator, room.roomId(), false);
		jdbc.update("UPDATE room_members SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) "
						+ "WHERE room_id = ? AND account_id = ?",
				room.roomId(), creator);

		roomLifecycleScheduler.processCreatorDisconnects();

		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals(creator, jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND left_at IS NULL",
				Integer.class, room.roomId()));
	}

	@Test
	void creatorDisconnectAfterMatchStartDoesNotTransferLobbyOwnership() {
		String creator = createTestAccount("MatchCreator");
		String guest = createTestAccount("MatchGuest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		for (String account : List.of(creator, guest)) {
			rooms.setConnected(account, room.roomId(), true);
			rooms.setReady(account, room.roomId(), true);
		}
		matches.start(room.roomId(), creator);
		rooms.setConnected(creator, room.roomId(), false);
		jdbc.update("UPDATE room_members SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) "
						+ "WHERE room_id = ? AND account_id = ?",
				room.roomId(), creator);

		roomLifecycleScheduler.processCreatorDisconnects();

		assertEquals(creator, jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals("IN_MATCH", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
	}

	@Test
	void concurrentCreatorReconnectAndTimeoutTransferRemainSerialized() throws Exception {
		String creator = createTestAccount("RaceCreator");
		String earliest = createTestAccount("RaceEarliest");
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(earliest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		rooms.setConnected(creator, room.roomId(), true);
		rooms.setConnected(earliest, room.roomId(), true);
		rooms.setConnected(creator, room.roomId(), false);
		jdbc.update("UPDATE room_members SET disconnected_at = "
						+ "TIMESTAMPADD(SECOND, -61, CURRENT_TIMESTAMP(6)) "
						+ "WHERE room_id = ? AND account_id = ?",
				room.roomId(), creator);
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> reconnect = executor.submit(() -> {
				gate.await();
				rooms.setConnected(creator, room.roomId(), true);
				return null;
			});
			Future<?> timeout = executor.submit(() -> {
				gate.await();
				roomLifecycleScheduler.processCreatorDisconnects();
				return null;
			});
			gate.countDown();
			reconnect.get();
			timeout.get();
		} finally {
			executor.shutdownNow();
		}

		String owner = jdbc.queryForObject(
				"SELECT creator_account_id FROM rooms WHERE id = ?", String.class, room.roomId());
		org.junit.jupiter.api.Assertions.assertTrue(owner.equals(creator) || owner.equals(earliest));
		assertEquals("LOBBY", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, room.roomId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? "
						+ "AND connected = TRUE AND disconnected_at IS NULL",
				Integer.class, room.roomId(), creator));
	}

	@Test
	void unanimousRematchPreservesHistoryAndStartsFreshMatchWithRequesterAutoAccepted() throws Exception {
		CompletedMatch fixture = createCompletedMatch();
		List<String> historyBefore = historyRows(fixture.matchId());

		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		assertEquals("REMATCH_OFFERED", offered.eventName());
		Map<?, ?> offerSnapshot = (Map<?, ?>) rooms.snapshot(fixture.creatorAccountId(), fixture.roomId())
				.get("rematchOffer");
		assertEquals(offered.offerId(), offerSnapshot.get("offerId"));
		assertEquals(fixture.matchId(), offerSnapshot.get("matchId"));
		assertEquals(fixture.creatorAccountId(), offerSnapshot.get("requesterAccountId"));
		assertEquals(List.of(fixture.creatorAccountId()), offerSnapshot.get("acceptedAccountIds"));

		rooms.setConnected(fixture.guestAccountId(), fixture.roomId(), false);
		var unavailable = assertThrows(RematchService.RematchCommandException.class,
				() -> rematches.request(fixture.creatorAccountId(), fixture.matchId(),
						UUID.randomUUID().toString(), offered.stateVersion(), "1.2.3"));
		assertEquals("REMATCH_UNAVAILABLE", unavailable.code());
		var disconnected = assertThrows(RematchService.RematchCommandException.class,
				() -> rematches.accept(fixture.guestAccountId(), offered.offerId(),
						UUID.randomUUID().toString(), offered.stateVersion(), "1.2.3"));
		assertEquals("PLAYER_DISCONNECTED", disconnected.code());
		rooms.setConnected(fixture.guestAccountId(), fixture.roomId(), true);

		RematchService.RematchCommandResult accepted = rematches.accept(fixture.guestAccountId(),
				offered.offerId(), UUID.randomUUID().toString(), offered.stateVersion(), "1.2.3");
		assertNotNull(accepted.newMatch());
		assertNotEquals(fixture.matchId(), accepted.newMatch().matchId());
		assertEquals("ROLL", accepted.newMatch().phase());
		JsonNode freshState = objectMapper.readTree(accepted.newMatch().state());
		for (JsonNode token : freshState.path("tokens")) {
			assertEquals(-1, token.path("step").asInt());
		}
		assertEquals(2, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants WHERE match_id = ? AND control_mode = 'HUMAN'",
				Integer.class, accepted.newMatch().matchId()));
		assertEquals(historyBefore, historyRows(fixture.matchId()));
		assertEquals(2, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, fixture.roomId()));
		assertEquals(null, rooms.snapshot(fixture.creatorAccountId(), fixture.roomId()).get("rematchOffer"));
		assertEquals("ACCEPTED", jdbc.queryForObject(
				"SELECT status FROM rematch_offers WHERE id = ?", String.class, offered.offerId()));
	}

	@Test
	void decliningRematchClosesRoomAndDuplicateDeclineDoesNotApplyAgain() {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		String declineCommandId = UUID.randomUUID().toString();

		RematchService.RematchCommandResult declined = rematches.decline(fixture.guestAccountId(),
				offered.offerId(), declineCommandId, offered.stateVersion());

		assertEquals("REMATCH_DECLINED", declined.eventName());
		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, fixture.roomId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND left_at IS NULL",
				Integer.class, fixture.roomId()));
		assertEquals("DECLINED", jdbc.queryForObject(
				"SELECT status FROM rematch_offers WHERE id = ?", String.class, offered.offerId()));
		assertTrue(rematches.decline(fixture.guestAccountId(), offered.offerId(),
				declineCommandId, offered.stateVersion()).duplicate());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, fixture.roomId()));
	}

	@Test
	void offerExpiresAtTheExactSixtySecondBoundaryAndLapses() {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		jdbc.update("UPDATE rematch_offers SET expires_at = "
						+ "TIMESTAMPADD(SECOND, 1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				offered.offerId());
		assertTrue(rematches.processExpiredOffers().isEmpty());
		jdbc.update("UPDATE rematch_offers SET expires_at = CURRENT_TIMESTAMP(6) WHERE id = ?",
				offered.offerId());

		List<RematchService.RematchUpdate> lapsed = rematches.processExpiredOffers();

		assertEquals(1, lapsed.size());
		assertEquals("REMATCH_LAPSED", lapsed.get(0).eventName());
		assertEquals("LAPSED", jdbc.queryForObject(
				"SELECT status FROM rematch_offers WHERE id = ?", String.class, offered.offerId()));
		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, fixture.roomId()));
	}

	@Test
	void duplicateRequestsAndAcceptancesNeverCreateDuplicateOffersOrMatches() {
		CompletedMatch fixture = createCompletedMatch();
		String requestId = UUID.randomUUID().toString();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), requestId, fixture.stateVersion(), "1.2.3");

		assertTrue(rematches.request(fixture.creatorAccountId(), fixture.matchId(), requestId,
				fixture.stateVersion(), "1.2.3").duplicate());
		RematchService.RematchCommandResult repeatedRequest = rematches.request(fixture.guestAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), offered.stateVersion(), "1.2.3");
		assertEquals(offered.offerId(), repeatedRequest.offerId());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM rematch_offers WHERE active_room_id = ?",
				Integer.class, fixture.roomId()));

		String acceptId = UUID.randomUUID().toString();
		RematchService.RematchCommandResult accepted = rematches.accept(fixture.guestAccountId(),
				offered.offerId(), acceptId, offered.stateVersion(), "1.2.3");
		assertNotNull(accepted.newMatch());
		assertTrue(rematches.accept(fixture.guestAccountId(), offered.offerId(), acceptId,
				offered.stateVersion(), "1.2.3").duplicate());
		assertEquals(2, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, fixture.roomId()));
	}

	@Test
	void restartRecoveryRestartsTheFullOfferWindowAndLaterLapsesIt() {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		jdbc.update("UPDATE rematch_offers SET expires_at = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				offered.offerId());

		timerScheduler.recoverAfterRestart();

		Long secondsRemaining = jdbc.queryForObject(
				"SELECT TIMESTAMPDIFF(SECOND, CURRENT_TIMESTAMP(6), expires_at) "
						+ "FROM rematch_offers WHERE id = ?",
				Long.class, offered.offerId());
		assertTrue(secondsRemaining != null && secondsRemaining >= 59 && secondsRemaining <= 60);
		assertTrue(rematches.processExpiredOffers().isEmpty());
		jdbc.update("UPDATE rematch_offers SET expires_at = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				offered.offerId());
		assertEquals(1, rematches.processExpiredOffers().size());
		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, fixture.roomId()));
	}

	@Test
	void requestWindowClosesAtFiveMinutesButAnExistingOfferMayFinishAfterward() {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		jdbc.update("UPDATE rooms SET rematch_request_until = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				fixture.roomId());

		assertEquals(0, rematches.processExpiredRequestWindows().size());
		RematchService.RematchCommandResult accepted = rematches.accept(fixture.guestAccountId(),
				offered.offerId(), UUID.randomUUID().toString(), offered.stateVersion(), "1.2.3");

		assertNotNull(accepted.newMatch());
		assertEquals("IN_MATCH", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, fixture.roomId()));
	}

	@Test
	void departedOriginalParticipantPreventsRematchCreation() {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		rooms.leave(fixture.guestAccountId(), fixture.roomId());

		RematchService.RematchCommandException rejected = assertThrows(
				RematchService.RematchCommandException.class,
				() -> rematches.accept(fixture.creatorAccountId(), offered.offerId(),
						UUID.randomUUID().toString(), offered.stateVersion(), "1.2.3"));

		assertEquals("REMATCH_UNAVAILABLE", rejected.code());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, fixture.roomId()));
		assertEquals("OPEN", jdbc.queryForObject(
				"SELECT status FROM rematch_offers WHERE id = ?", String.class, offered.offerId()));
	}

	@Test
	void expiredRequestWindowWithoutAnOfferClosesRoomAndRejectsLateRequest() {
		CompletedMatch fixture = createCompletedMatch();
		jdbc.update("UPDATE rooms SET rematch_request_until = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				fixture.roomId());

		RematchService.RematchCommandException rejected = assertThrows(
				RematchService.RematchCommandException.class,
				() -> rematches.request(fixture.creatorAccountId(), fixture.matchId(),
						UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3"));
		List<RematchService.RematchUpdate> closed = rematches.processExpiredRequestWindows();

		assertEquals("REMATCH_WINDOW_CLOSED", rejected.code());
		assertEquals(1, closed.size());
		assertTrue(closed.get(0).roomSnapshotOnly());
		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, fixture.roomId()));
	}

	@Test
	void missingInvalidAndUnsupportedClientVersionsCannotCreateOffers() {
		CompletedMatch fixture = createCompletedMatch();
		for (String clientVersion : new String[] { null, "invalid", "1.2.2" }) {
			RematchClientCompatibility.ClientVersionRejectedException rejected = assertThrows(
					RematchClientCompatibility.ClientVersionRejectedException.class,
					() -> rematches.request(fixture.creatorAccountId(), fixture.matchId(),
							UUID.randomUUID().toString(), fixture.stateVersion(), clientVersion));
			assertEquals("CLIENT_VERSION_UNSUPPORTED", rejected.code());
		}
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM rematch_offers WHERE room_id = ?", Integer.class, fixture.roomId()));
	}

	@Test
	void concurrentAcceptAndDeclineCannotCreateMoreThanOneNewMatch() throws Exception {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		String acceptId = UUID.randomUUID().toString();
		String declineId = UUID.randomUUID().toString();
		try {
			Future<String> accept = executor.submit(() -> {
				gate.await();
				try {
					return rematches.accept(fixture.guestAccountId(), offered.offerId(), acceptId,
							offered.stateVersion(), "1.2.3").eventName();
				} catch (RematchService.RematchCommandException exception) {
					return "REJECTED";
				}
			});
			Future<String> decline = executor.submit(() -> {
				gate.await();
				try {
					return rematches.decline(fixture.guestAccountId(), offered.offerId(), declineId,
							offered.stateVersion()).eventName();
				} catch (RematchService.RematchCommandException exception) {
					return "REJECTED";
				}
			});
			gate.countDown();
			accept.get(10, TimeUnit.SECONDS);
			decline.get(10, TimeUnit.SECONDS);
		} finally {
			executor.shutdownNow();
		}
		String status = jdbc.queryForObject(
				"SELECT status FROM rematch_offers WHERE id = ?", String.class, offered.offerId());
		assertTrue(status.equals("ACCEPTED") || status.equals("DECLINED"));
		assertEquals(status.equals("ACCEPTED") ? 2 : 1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, fixture.roomId()));
	}

	@Test
	void concurrentAcceptDeclineAndExpiryLapseOnlyOnceAtDeadline() throws Exception {
		CompletedMatch fixture = createCompletedMatch();
		RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
				fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
		jdbc.update("UPDATE rematch_offers SET expires_at = "
						+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				offered.offerId());
		CountDownLatch gate = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(3);
		try {
			Future<?> accept = executor.submit(() -> {
				gate.await();
				try {
					rematches.accept(fixture.guestAccountId(), offered.offerId(), UUID.randomUUID().toString(),
							offered.stateVersion(), "1.2.3");
				} catch (RematchService.RematchCommandException ignored) {
					// The competing terminal transition has already won.
				}
				return null;
			});
			Future<?> decline = executor.submit(() -> {
				gate.await();
				try {
					rematches.decline(fixture.guestAccountId(), offered.offerId(), UUID.randomUUID().toString(),
							offered.stateVersion());
				} catch (RematchService.RematchCommandException ignored) {
					// The competing terminal transition has already won.
				}
				return null;
			});
			Future<?> expire = executor.submit(() -> {
				gate.await();
				rematches.processExpiredOffers();
				return null;
			});
			gate.countDown();
			accept.get(10, TimeUnit.SECONDS);
			decline.get(10, TimeUnit.SECONDS);
			expire.get(10, TimeUnit.SECONDS);
		} finally {
			executor.shutdownNow();
		}
		assertEquals("LAPSED", jdbc.queryForObject(
				"SELECT status FROM rematch_offers WHERE id = ?", String.class, offered.offerId()));
		assertEquals("CLOSED", jdbc.queryForObject(
				"SELECT status FROM rooms WHERE id = ?", String.class, fixture.roomId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM matches WHERE room_id = ?", Integer.class, fixture.roomId()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_events WHERE match_id = ? AND event_type = 'REMATCH_LAPSED'",
				Integer.class, fixture.matchId()));
	}

	@Test
	void websocketRematchEventsIncludeRoomOfferAndFreshMatchSnapshots() throws Exception {
		CompletedMatch fixture = createCompletedMatch();
		ConnectedSocket creator = openAuthenticatedSocket(fixture.creatorAccountId(), fixture.roomId(), "1.2.3");
		ConnectedSocket guest = openAuthenticatedSocket(fixture.guestAccountId(), fixture.roomId(), "1.2.3");
		try {
			JsonNode initialRoom = creator.initialRoom();
			assertTrue(initialRoom.path("snapshot").has("rematchOffer"));
			assertTrue(initialRoom.path("snapshot").path("rematchOffer").isNull());

			creator.socket().sendText(commandFrame(fixture, "REMATCH_REQUEST", null,
					UUID.randomUUID().toString(), fixture.stateVersion()).toString(), true).get();
			JsonNode offered = awaitEvent(guest.listener(), "REMATCH_OFFERED");
			String offerId = offered.path("snapshot").path("rematchOffer").path("offerId").asText();
			assertEquals(fixture.matchId(), offered.path("snapshot").path("rematchOffer").path("matchId").asText());
			assertEquals(fixture.creatorAccountId(),
					offered.path("snapshot").path("rematchOffer").path("requesterAccountId").asText());
			assertEquals(1, offered.path("snapshot").path("rematchOffer")
					.path("acceptedAccountIds").size());
			long offerStateVersion = offered.path("stateVersion").asLong();

			guest.socket().sendText(commandFrame(fixture, "REMATCH_ACCEPT", offerId,
					UUID.randomUUID().toString(), offerStateVersion).toString(), true).get();
			awaitEvent(creator.listener(), "REMATCH_ACCEPTED");
			JsonNode newMatch = awaitEvent(creator.listener(), "MATCH_SNAPSHOT");
			assertNotEquals(fixture.matchId(), newMatch.path("matchId").asText());
			for (JsonNode token : newMatch.path("snapshot").path("tokens")) {
				assertEquals(-1, token.path("step").asInt());
			}
			awaitEvent(guest.listener(), "REMATCH_ACCEPTED");
			awaitEvent(guest.listener(), "MATCH_SNAPSHOT");
		} finally {
			creator.socket().sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get();
			guest.socket().sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get();
		}
	}

	@Test
	void unsupportedWebSocketAppVersionUsesCommandRejectedErrorContract() throws Exception {
		CompletedMatch fixture = createCompletedMatch();
		ConnectedSocket creator = openAuthenticatedSocket(fixture.creatorAccountId(), fixture.roomId(), "1.2.2");
		try {
			creator.socket().sendText(commandFrame(fixture, "REMATCH_REQUEST", null,
					UUID.randomUUID().toString(), fixture.stateVersion()).toString(), true).get();
			JsonNode rejected = awaitEvent(creator.listener(), "COMMAND_REJECTED");
			assertEquals("CLIENT_VERSION_UNSUPPORTED", rejected.path("code").asText());
			assertEquals(0, jdbc.queryForObject(
					"SELECT COUNT(*) FROM rematch_offers WHERE room_id = ?", Integer.class, fixture.roomId()));
		} finally {
			creator.socket().sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get();
		}
	}

	@Test
	void lapseBroadcastsRoomSnapshotWithoutAnActiveOffer() throws Exception {
		CompletedMatch fixture = createCompletedMatch();
		ConnectedSocket creator = openAuthenticatedSocket(fixture.creatorAccountId(), fixture.roomId(), "1.2.3");
		try {
			RematchService.RematchCommandResult offered = rematches.request(fixture.creatorAccountId(),
					fixture.matchId(), UUID.randomUUID().toString(), fixture.stateVersion(), "1.2.3");
			jdbc.update("UPDATE rematch_offers SET expires_at = "
							+ "TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
					offered.offerId());

			timerScheduler.processExpiredTimers();

			JsonNode lapsed = awaitEvent(creator.listener(), "REMATCH_LAPSED");
			assertEquals("CLOSED", lapsed.path("snapshot").path("status").asText());
			assertTrue(lapsed.path("snapshot").path("rematchOffer").isNull());
			assertEquals(0, lapsed.path("snapshot").path("players").size());
		} finally {
			creator.socket().sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get();
		}
	}

	private CompletedMatch createCompletedMatch() {
		String creator = createTestAccount("R" + UUID.randomUUID().toString().substring(0, 8));
		String guest = createTestAccount("R" + UUID.randomUUID().toString().substring(0, 8));
		RoomDtos.RoomResponse room = rooms.create(creator);
		rooms.join(guest, new RoomDtos.JoinRoomRequest(room.code(), room.invitationToken()));
		for (String account : List.of(creator, guest)) {
			rooms.setConnected(account, room.roomId(), true);
			rooms.setReady(account, room.roomId(), true);
		}
		MatchDtos.MatchResponse started = matches.start(room.roomId(), creator);
		jdbc.update("UPDATE matches SET phase = 'GAME_OVER', outcome = 'TEST_WIN', "
						+ "ended_at = CURRENT_TIMESTAMP(6), turn_deadline_at = NULL, state_version = 2 "
						+ "WHERE id = ?",
				started.matchId());
		jdbc.update("UPDATE rooms SET rematch_request_until = "
						+ "TIMESTAMPADD(SECOND, 300, CURRENT_TIMESTAMP(6)) WHERE id = ?",
				room.roomId());
		List<HistoryParticipant> participants = jdbc.query(
				"SELECT account_id, player_colour, display_name_snapshot FROM match_participants "
						+ "WHERE match_id = ? ORDER BY seat_number",
				(result, row) -> new HistoryParticipant(result.getString("account_id"),
						result.getString("player_colour"), result.getString("display_name_snapshot")),
				started.matchId());
		for (int index = 0; index < participants.size(); index++) {
			HistoryParticipant participant = participants.get(index);
			jdbc.update("INSERT INTO match_history "
							+ "(match_id, account_id, result, player_colour, duration_seconds, played_at, "
							+ "display_name_snapshot) VALUES (?, ?, ?, ?, 1, CURRENT_TIMESTAMP(6), ?)",
					started.matchId(), participant.accountId(), index == 0 ? "WIN" : "LOSS",
					participant.playerColour(), participant.displayName());
		}
		return new CompletedMatch(room.roomId(), started.matchId(), creator, guest, 2);
	}

	private List<String> historyRows(String matchId) {
		return jdbc.query("SELECT CONCAT(account_id, ':', result, ':', player_colour, ':', "
						+ "duration_seconds, ':', display_name_snapshot) AS history_row "
						+ "FROM match_history WHERE match_id = ? ORDER BY account_id",
				(result, row) -> result.getString("history_row"), matchId);
	}

	private ConnectedSocket openAuthenticatedSocket(String accountId, String roomId, String appVersion)
			throws Exception {
		String sessionId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO auth_sessions (id, account_id, refresh_token_hash) VALUES (?, ?, ?)",
				sessionId, accountId, randomHash());
		String ticket = requestTicket(accountId, sessionId, roomId);
		CapturingSocketListener listener = new CapturingSocketListener();
		WebSocket socket = openSocket(listener);
		ObjectNode authentication = objectMapper.createObjectNode();
		authentication.put("type", "authenticate");
		authentication.put("ticket", ticket);
		if (appVersion != null) {
			authentication.put("appVersion", appVersion);
		}
		socket.sendText(authentication.toString(), true).get(5, TimeUnit.SECONDS);
		JsonNode initialRoom = awaitEvent(listener, "ROOM_SNAPSHOT");
		return new ConnectedSocket(socket, listener, initialRoom, sessionId);
	}

	private ObjectNode commandFrame(CompletedMatch fixture, String command, String offerId,
			String commandId, long stateVersion) {
		ObjectNode frame = objectMapper.createObjectNode();
		frame.put("type", "command");
		frame.put("commandId", commandId);
		frame.put("stateVersion", stateVersion);
		frame.put("roomId", fixture.roomId());
		frame.put("matchId", fixture.matchId());
		frame.put("command", command);
		if (offerId != null) {
			frame.putObject("payload").put("offerId", offerId);
		}
		return frame;
	}

	private JsonNode awaitEvent(CapturingSocketListener listener, String eventName) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			long remaining = deadline - System.nanoTime();
			String message = listener.messages.poll(remaining, TimeUnit.NANOSECONDS);
			if (message == null) {
				break;
			}
			JsonNode event = objectMapper.readTree(message);
			if (eventName.equals(event.path("event").asText())) {
				return event;
			}
			if ("COMMAND_REJECTED".equals(event.path("event").asText())) {
				throw new AssertionError("Unexpected rejected command: " + event.path("code").asText());
			}
		}
		throw new AssertionError("Timed out waiting for WebSocket event " + eventName);
	}

	private boolean tryRoll(CountDownLatch gate, String accountId, String matchId) throws Exception {
		gate.await();
		try {
			matches.command(accountId, matchId, new MatchDtos.CommandRequest(
					UUID.randomUUID().toString(), "ROLL", 1, null));
			return true;
		} catch (IllegalStateException staleOrConflict) {
			return false;
		}
	}

	private String createTestAccount(String name) {
		String accountId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO accounts (id, account_kind) VALUES (?, 'GUEST')", accountId);
		jdbc.update("INSERT INTO player_profiles (account_id, display_name, avatar_code) VALUES (?, ?, 'avatar-01')",
				accountId, name);
		return accountId;
	}

	private void assertLobbyHasFreshInactivityDeadline(String roomId) {
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM rooms WHERE id = ? "
						+ "AND expires_at > TIMESTAMPADD(SECOND, 890, CURRENT_TIMESTAMP(6))",
				Integer.class, roomId));
	}

	private byte[] randomHash() {
		byte[] value = new byte[32];
		new SecureRandom().nextBytes(value);
		return value;
	}

	private HttpResponse<String> postGuest(String deviceId, String displayName) throws Exception {
		String body = objectMapper.writeValueAsString(
				new GuestDtos.GuestCreateRequest(deviceId, displayName));
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/v1/auth/guest"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
	}

	private AccountUpgradeService.SwitchConfirmationRequired initiateSwitch(
			GuestDtos.SessionResponse guest, ProviderType provider, String subject) {
		AccountUpgradeService.UpgradeOutcome outcome = accountUpgrades.upgrade(
				guest.accountId(), guest.sessionId(), provider, subject, null);
		assertTrue(outcome instanceof AccountUpgradeService.SwitchConfirmationRequired);
		return (AccountUpgradeService.SwitchConfirmationRequired) outcome;
	}

	private boolean tryConfirmSwitch(
			CountDownLatch gate,
			GuestDtos.SessionResponse guest,
			AccountUpgradeService.SwitchConfirmationRequired pending,
			String subject) throws Exception {
		gate.await();
		try {
			accountUpgrades.confirm(
					guest.accountId(), guest.sessionId(), pending.confirmationToken(),
					ProviderType.GOOGLE, subject, null, true);
			return true;
		} catch (AccountLifecycleException expectedAfterAnotherConfirmation) {
			return false;
		}
	}

	private HttpResponse<String> postAuthorizedJson(String path, String accessToken, String body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + path))
				.header("Authorization", "Bearer " + accessToken)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
	}

	private String requestTicket(String account, String sessionId, String roomId) throws Exception {
		String token = jwtService.createAccessToken(account, sessionId, 900);
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/v1/realtime/tickets"))
				.header("Authorization", "Bearer " + token)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"roomId\":\"" + roomId + "\"}"))
				.build();
		HttpResponse<String> response = HttpClient.newHttpClient().send(
				request, HttpResponse.BodyHandlers.ofString());
		assertEquals(200, response.statusCode());
		return objectMapper.readTree(response.body()).path("ticket").asText();
	}

	private WebSocket openSocket(CapturingSocketListener listener) throws Exception {
		return HttpClient.newHttpClient().newWebSocketBuilder()
				.connectTimeout(Duration.ofSeconds(5))
				.buildAsync(URI.create("ws://localhost:" + port + "/ws/v1"), listener)
				.get(5, TimeUnit.SECONDS);
	}

	private static final class CapturingSocketListener implements WebSocket.Listener {
		private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
		private final BlockingQueue<Integer> closeCodes = new LinkedBlockingQueue<>();
		private final StringBuilder currentMessage = new StringBuilder();

		@Override
		public void onOpen(WebSocket webSocket) {
			webSocket.request(1);
		}

		@Override
		public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
			currentMessage.append(data);
			if (last) {
				messages.add(currentMessage.toString());
				currentMessage.setLength(0);
			}
			webSocket.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
			webSocket.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
			closeCodes.add(statusCode);
			return null;
		}
	}

	private record CompletedMatch(String roomId, String matchId, String creatorAccountId,
			String guestAccountId, long stateVersion) {}
	private record HistoryParticipant(String accountId, String playerColour, String displayName) {}
	private record ConnectedSocket(WebSocket socket, CapturingSocketListener listener, JsonNode initialRoom,
			String sessionId) {}
}
