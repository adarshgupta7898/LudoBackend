package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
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
class GuestAccountRestartIntegrationTest {
	private static final String DEVICE_ID = "restart-guest-" + UUID.randomUUID();
	private static String accountId;

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("ludo_guest_restart")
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
	private JdbcTemplate jdbc;

	@Test
	@Order(1)
	@DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
	void persistsGuestBeforeApplicationContextRestart() {
		GuestDtos.SessionResponse response = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(DEVICE_ID, "Restart Guest"));

		assertNotNull(response.accountId());
		assertEquals(response.accountId(), response.profileId());
		accountId = response.accountId();
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles p JOIN accounts a ON a.id = p.account_id "
						+ "WHERE p.account_id = ?",
				Integer.class, accountId));
	}

	@Test
	@Order(2)
	void resumesSameGuestAfterFreshApplicationContext() {
		assertNotNull(accountId);

		GuestDtos.SessionResponse response = guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest(DEVICE_ID, "Changed Display Name"));

		assertEquals(accountId, response.accountId());
		assertEquals(accountId, response.profileId());
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM accounts WHERE id = ?", Integer.class, accountId));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM player_profiles WHERE account_id = ?", Integer.class, accountId));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM provider_identities WHERE account_id = ? AND provider = 'GUEST'",
				Integer.class, accountId));
	}
}
