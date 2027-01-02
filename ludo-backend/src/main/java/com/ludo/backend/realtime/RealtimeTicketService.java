package com.ludo.backend.realtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RealtimeTicketService {
	private static final int TICKET_LIFETIME_SECONDS = 30;
	private final JdbcTemplate jdbc;
	private final SecureRandom random = new SecureRandom();

	public RealtimeTicketService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Transactional
	public TicketResponse issue(String accountId, String sessionId, String roomId) {
		if (sessionId == null || sessionId.isBlank()) {
			throw new IllegalArgumentException("Authenticated session is required");
		}
		Integer activeSession = jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions s JOIN accounts a ON a.id = s.account_id "
						+ "WHERE s.id = ? AND s.account_id = ? AND s.revoked_at IS NULL AND a.deleted_at IS NULL",
				Integer.class, sessionId, accountId);
		if (activeSession == null || activeSession != 1) {
			throw new IllegalArgumentException("Authentication session is no longer active");
		}
		Integer activeMembership = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members rm JOIN rooms r ON r.id = rm.room_id "
						+ "WHERE rm.room_id = ? AND rm.account_id = ? AND rm.left_at IS NULL AND r.status <> 'CLOSED'",
				Integer.class, roomId, accountId);
		if (activeMembership == null || activeMembership != 1) {
			throw new IllegalArgumentException("Account is not an active member of this room");
		}

		byte[] rawTicket = new byte[32];
		random.nextBytes(rawTicket);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(rawTicket);
		Instant expiresAt = Instant.now().plusSeconds(TICKET_LIFETIME_SECONDS);
		jdbc.update("INSERT INTO realtime_connection_tickets "
						+ "(id, token_hash, account_id, session_id, room_id, expires_at) "
						+ "VALUES (?, ?, ?, ?, ?, ?)",
				UUID.randomUUID().toString(), hash(token), accountId, sessionId, roomId,
				Timestamp.from(expiresAt));
		return new TicketResponse(token, expiresAt);
	}

	@Transactional
	public TicketIdentity consume(String token) {
		if (token == null || token.isBlank()) {
			throw new IllegalArgumentException("Connection ticket is required");
		}
		byte[] tokenHash = hash(token);
		TicketIdentity identity = jdbc.query(
				"SELECT account_id, session_id, room_id FROM realtime_connection_tickets "
						+ "WHERE token_hash = ? AND expires_at > CURRENT_TIMESTAMP(6) "
						+ "AND consumed_at IS NULL FOR UPDATE",
				result -> result.next()
						? new TicketIdentity(result.getString("account_id"), result.getString("session_id"),
								result.getString("room_id"))
						: null,
				tokenHash);
		if (identity == null) {
			throw new IllegalArgumentException("Connection ticket is invalid, expired or already used");
		}
		int consumed = jdbc.update("UPDATE realtime_connection_tickets "
						+ "SET consumed_at = CURRENT_TIMESTAMP(6) WHERE token_hash = ? "
						+ "AND consumed_at IS NULL AND expires_at > CURRENT_TIMESTAMP(6)",
				tokenHash);
		if (consumed != 1) {
			throw new IllegalArgumentException("Connection ticket is invalid, expired or already used");
		}
		Integer validSession = jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions s JOIN accounts a ON a.id = s.account_id "
						+ "JOIN room_members rm ON rm.account_id = s.account_id "
						+ "JOIN rooms r ON r.id = rm.room_id "
						+ "WHERE s.id = ? AND s.account_id = ? AND s.revoked_at IS NULL "
						+ "AND a.deleted_at IS NULL AND rm.room_id = ? AND rm.left_at IS NULL "
						+ "AND r.status <> 'CLOSED'",
				Integer.class, identity.sessionId(), identity.accountId(), identity.roomId());
		if (validSession == null || validSession != 1) {
			throw new IllegalArgumentException("Connection ticket is no longer authorized");
		}
		return identity;
	}

	@Transactional(readOnly = true)
	public boolean isSessionActive(String accountId, String sessionId) {
		Integer active = jdbc.queryForObject(
				"SELECT COUNT(*) FROM auth_sessions s JOIN accounts a ON a.id = s.account_id "
						+ "WHERE s.id = ? AND s.account_id = ? AND s.revoked_at IS NULL AND a.deleted_at IS NULL",
				Integer.class, sessionId, accountId);
		return active != null && active == 1;
	}

	private byte[] hash(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		} catch (Exception exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	public record TicketResponse(String ticket, Instant expiresAt) {}
	public record TicketIdentity(String accountId, String sessionId, String roomId) {}
}
