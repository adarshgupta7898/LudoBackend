package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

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
class GuestAccountRollbackIntegrationTest {
	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("ludo_guest_rollback")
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

	@Autowired
	private EntityManager entityManager;

	@MockitoBean
	private PlayerProfileRepository profiles;

	@BeforeEach
	void failProfilePersistenceAfterFlushingPendingIdentityRows() {
		doAnswer(invocation -> {
			entityManager.flush();
			throw new IllegalStateException("forced guest profile persistence failure");
		}).when(profiles).save(any(PlayerProfile.class));
	}

	@Test
	void profilePersistenceFailureRollsBackEarlierGuestRows() {
		int accountsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class);
		int providersBefore = jdbc.queryForObject("SELECT COUNT(*) FROM provider_identities", Integer.class);
		int profilesBefore = jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles", Integer.class);
		int sessionsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class);

		assertThrows(IllegalStateException.class, () -> guestAccounts.createOrResume(
				new GuestDtos.GuestCreateRequest("guest-rollback-" + UUID.randomUUID(), "Rollback Guest")));

		assertEquals(accountsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class));
		assertEquals(providersBefore, jdbc.queryForObject("SELECT COUNT(*) FROM provider_identities", Integer.class));
		assertEquals(profilesBefore, jdbc.queryForObject("SELECT COUNT(*) FROM player_profiles", Integer.class));
		assertEquals(sessionsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class));
	}
}
