package com.ludo.backend.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
class FlywayMigrationTest {

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("ludo")
			.withUsername("ludo")
			.withPassword("test-only-password");

	@Test
	void appliesIdentitySchemaToSupportedMysql() throws Exception {
		Flyway flyway = Flyway.configure()
				.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
				.locations("classpath:db/migration")
				.load();

		assertEquals(15, flyway.migrate().migrationsExecuted);
		try (Connection connection = DriverManager.getConnection(
				MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement();
				ResultSet tables = statement.executeQuery(
						"SELECT COUNT(*) FROM information_schema.tables "
								+ "WHERE table_schema = DATABASE() AND table_name IN "
								+ "('accounts', 'provider_identities', 'player_profiles', "
								+ "'auth_sessions', 'account_deletion_codes', 'account_roles', "
								+ "'rooms', 'room_members', 'matches', 'match_participants', "
								+ "'match_commands', 'match_events', 'match_history', "
								+ "'player_statistics', 'player_blocks', 'moderation_reports', "
								+ "'auth_refresh_rotations', 'moderation_admin_audit', "
								+ "'realtime_connection_tickets', 'rematch_offers', "
								+ "'rematch_offer_participants', 'rematch_commands', "
								+ "'admin_role_audit', 'provider_revocation_attempts', "
								+ "'account_switch_requests')")) {
			tables.next();
			assertEquals(25, tables.getInt(1));
		}
		try (Connection connection = DriverManager.getConnection(
				MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement();
				ResultSet columns = statement.executeQuery(
						"SELECT COUNT(*) FROM information_schema.columns "
								+ "WHERE table_schema = DATABASE() AND table_name = 'room_members' "
								+ "AND column_name = 'disconnected_at'")) {
			columns.next();
			assertEquals(1, columns.getInt(1));
		}
		try (Connection connection = DriverManager.getConnection(
				MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement();
				ResultSet indexes = statement.executeQuery(
						"SELECT COUNT(*) FROM information_schema.statistics "
								+ "WHERE table_schema = DATABASE() AND table_name = 'room_members' "
								+ "AND index_name = 'ix_room_members_disconnected_at'")) {
			indexes.next();
			assertEquals(1, indexes.getInt(1));
		}
		try (Connection connection = DriverManager.getConnection(
				MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement();
				ResultSet columns = statement.executeQuery(
						"SELECT COUNT(*) FROM information_schema.columns "
								+ "WHERE table_schema = DATABASE() AND table_name = 'rooms' "
								+ "AND column_name = 'rematch_request_until'")) {
			columns.next();
			assertEquals(1, columns.getInt(1));
		}
		try (Connection connection = DriverManager.getConnection(
				MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement();
				ResultSet indexes = statement.executeQuery(
						"SELECT COUNT(*) FROM information_schema.statistics "
								+ "WHERE table_schema = DATABASE() AND table_name = 'rematch_offers' "
								+ "AND index_name = 'uk_rematch_offers_active_room' AND non_unique = 0")) {
			indexes.next();
			assertEquals(1, indexes.getInt(1));
		}
	}
}
