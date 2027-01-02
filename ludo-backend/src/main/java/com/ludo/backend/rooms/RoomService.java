package com.ludo.backend.rooms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoomService {
	private static final long LOBBY_INACTIVITY_SECONDS = 15 * 60;
	private static final long LOBBY_MAX_LIFETIME_HOURS = 2;

	private final RoomRepository rooms;
	private final JdbcTemplate jdbc;
	private final SecureRandom random = new SecureRandom();

	public RoomService(RoomRepository rooms, JdbcTemplate jdbc) {
		this.rooms = rooms;
		this.jdbc = jdbc;
	}

	@Transactional
	public RoomDtos.RoomResponse create(String accountId) {
		Integer activeRooms = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE account_id = ? AND left_at IS NULL",
				Integer.class, accountId);
		if (activeRooms != null && activeRooms > 0) {
			throw new IllegalStateException("Account is already in an active room or match");
		}
		String code;
		do {
			code = generateCode();
		} while (rooms.existsByCodeAndStatusNot(code, "CLOSED"));
		String invitationToken = randomToken();
		byte[] invitationHash = sha256(invitationToken);
		Room room = new Room(UUID.randomUUID().toString(), code, invitationHash, accountId, Instant.now());
		rooms.saveAndFlush(room);
		jdbc.update("INSERT INTO room_members (room_id, account_id, seat_number) VALUES (?, ?, 0)",
				room.getId(), accountId);
		return new RoomDtos.RoomResponse(room.getId(), room.getCode(), room.getStatus(), room.getExpiresAt(), invitationToken);
	}

	@Transactional(noRollbackFor = RoomExpiredException.class)
	public RoomDtos.RoomResponse join(String accountId, RoomDtos.JoinRoomRequest request) {
		Room room = rooms.lockByCodeAndStatus(request.code(), "LOBBY")
				.orElseThrow(() -> new IllegalArgumentException("Room not found or closed"));
		if (isLobbyExpired(room)) {
			closeLobby(room);
			rooms.save(room);
			throw new RoomExpiredException();
		}
		if (!MessageDigest.isEqual(room.getInvitationTokenHash(), sha256(request.invitationToken()))) {
			throw new IllegalArgumentException("Invalid invitation token");
		}
		Integer existing = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				Integer.class, room.getId(), accountId);
		if (existing != null && existing > 0) {
			return new RoomDtos.RoomResponse(room.getId(), room.getCode(), room.getStatus(), room.getExpiresAt(), null);
		}
		Integer activeRooms = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE account_id = ? AND left_at IS NULL",
				Integer.class, accountId);
		if (activeRooms != null && activeRooms > 0) {
			throw new IllegalStateException("Account is already in an active room or match");
		}
		Integer memberCount = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND left_at IS NULL",
				Integer.class, room.getId());
		if (memberCount != null && memberCount >= 4) {
			throw new IllegalStateException("Room is full");
		}
		Integer seat = jdbc.queryForObject(
				"SELECT candidate.seat_number FROM (SELECT 0 AS seat_number UNION ALL SELECT 1 "
						+ "UNION ALL SELECT 2 UNION ALL SELECT 3) candidate "
						+ "LEFT JOIN room_members member ON member.room_id = ? "
						+ "AND member.seat_number = candidate.seat_number AND member.left_at IS NULL "
						+ "WHERE member.account_id IS NULL ORDER BY candidate.seat_number LIMIT 1",
				Integer.class, room.getId());
		if (seat == null) {
			throw new IllegalStateException("No room seat is available");
		}
		jdbc.update("INSERT INTO room_members (room_id, account_id, seat_number) VALUES (?, ?, ?)",
				room.getId(), accountId, seat);
		touchLobby(room, Instant.now());
		rooms.save(room);
		return new RoomDtos.RoomResponse(room.getId(), room.getCode(), room.getStatus(), room.getExpiresAt(), null);
	}

	@Transactional(noRollbackFor = RoomExpiredException.class)
	public void leave(String accountId, String roomId) {
		Room room = rooms.lockById(roomId).orElseThrow();
		if ("IN_MATCH".equals(room.getStatus())) {
			Integer activeMatches = jdbc.queryForObject(
					"SELECT COUNT(*) FROM matches WHERE room_id = ? AND phase IN ('ROLL', 'MOVE')",
					Integer.class, roomId);
			if (activeMatches != null && activeMatches > 0) {
				throw new IllegalStateException("Use the active match leave command");
			}
		}
		if ("LOBBY".equals(room.getStatus()) && isLobbyExpired(room)) {
			closeLobby(room);
			rooms.save(room);
			throw new RoomExpiredException();
		}
		Integer member = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				Integer.class, roomId, accountId);
		if (member == null || member == 0) {
			throw new IllegalArgumentException("Account is not an active room member");
		}
		jdbc.update("UPDATE room_members SET left_at = CURRENT_TIMESTAMP(6), connected = FALSE, "
				+ "disconnected_at = NULL, deliberately_left = TRUE "
				+ "WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				roomId, accountId);
		if ("LOBBY".equals(room.getStatus()) && room.getCreatorAccountId().equals(accountId)) {
			String nextCreator = jdbc.query("SELECT account_id FROM room_members WHERE room_id = ? "
					+ "AND left_at IS NULL AND connected = TRUE "
					+ "ORDER BY joined_at, account_id LIMIT 1 FOR UPDATE",
					result -> result.next() ? result.getString(1) : null, roomId);
			if (nextCreator == null) {
				closeLobby(room);
			} else {
				room.setCreatorAccountId(nextCreator);
			}
		}
		if ("LOBBY".equals(room.getStatus())) {
			touchLobby(room, Instant.now());
		}
		rooms.save(room);
	}

	@Transactional
	public void setConnected(String accountId, String roomId, boolean connected) {
		rooms.lockById(roomId).orElseThrow();
		int updated;
		if (connected) {
			updated = jdbc.update("UPDATE room_members SET connected = TRUE, disconnected_at = NULL "
					+ "WHERE room_id = ? AND account_id = ? AND left_at IS NULL", roomId, accountId);
		} else {
			updated = jdbc.update("UPDATE room_members SET connected = FALSE, "
					+ "disconnected_at = COALESCE(disconnected_at, CURRENT_TIMESTAMP(6)) "
					+ "WHERE room_id = ? AND account_id = ? AND left_at IS NULL", roomId, accountId);
		}
		if (updated != 1) {
			throw new IllegalArgumentException("Account is not an active room member");
		}
	}

	@Transactional(noRollbackFor = RoomExpiredException.class)
	public void setReady(String accountId, String roomId, boolean ready) {
		Room room = rooms.lockById(roomId).orElseThrow();
		if (!"LOBBY".equals(room.getStatus())) {
			throw new IllegalStateException("Ready status can only change in a lobby");
		}
		if (isLobbyExpired(room)) {
			closeLobby(room);
			rooms.save(room);
			throw new RoomExpiredException();
		}
		int updated = jdbc.update("UPDATE room_members SET ready_state = ? WHERE room_id = ? "
				+ "AND account_id = ? AND left_at IS NULL", ready, roomId, accountId);
		if (updated != 1) {
			throw new IllegalArgumentException("Account is not an active room member");
		}
		touchLobby(room, Instant.now());
		rooms.save(room);
	}

	@Transactional
	public List<String> processExpiredLobbies() {
		List<String> dueRoomIds = jdbc.query(
				"SELECT id FROM rooms WHERE status = 'LOBBY' AND "
						+ "(expires_at <= CURRENT_TIMESTAMP(6) OR created_at <= "
						+ "TIMESTAMPADD(HOUR, -?, CURRENT_TIMESTAMP(6))) "
						+ "ORDER BY expires_at LIMIT 100",
				(result, row) -> result.getString(1), LOBBY_MAX_LIFETIME_HOURS);
		List<String> expired = new ArrayList<>();
		for (String roomId : dueRoomIds) {
			Room room = rooms.lockById(roomId).orElse(null);
			if (room == null || !"LOBBY".equals(room.getStatus()) || !isLobbyExpired(room)) {
				continue;
			}
			closeLobby(room);
			room.touch(Instant.now());
			rooms.save(room);
			expired.add(roomId);
		}
		return expired;
	}

	@Transactional
	public void recoverLobbyInactivityDeadlines() {
		jdbc.update("UPDATE rooms SET expires_at = "
						+ "TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)) WHERE status = 'LOBBY'",
				LOBBY_INACTIVITY_SECONDS);
	}

	@Transactional
	public List<CreatorTransfer> processDueCreatorTransfers() {
		List<String> dueRoomIds = jdbc.query(
				"SELECT r.id FROM rooms r JOIN room_members creator "
						+ "ON creator.room_id = r.id AND creator.account_id = r.creator_account_id "
						+ "WHERE r.status = 'LOBBY' AND creator.left_at IS NULL "
						+ "AND creator.connected = FALSE "
						+ "AND creator.disconnected_at <= TIMESTAMPADD(SECOND, -60, CURRENT_TIMESTAMP(6)) "
						+ "ORDER BY creator.disconnected_at LIMIT 100",
				(result, row) -> result.getString(1));
		List<CreatorTransfer> transfers = new ArrayList<>();
		for (String roomId : dueRoomIds) {
			Room room = rooms.lockById(roomId).orElse(null);
			if (room == null || !"LOBBY".equals(room.getStatus())) {
				continue;
			}
			if (isLobbyExpired(room)) {
				closeLobby(room);
				room.touch(Instant.now());
				rooms.save(room);
				transfers.add(new CreatorTransfer(roomId, null));
				continue;
			}
			List<String> disconnectedCreator = jdbc.query(
					"SELECT account_id FROM room_members WHERE room_id = ? AND account_id = ? "
							+ "AND left_at IS NULL AND connected = FALSE "
							+ "AND disconnected_at <= TIMESTAMPADD(SECOND, -60, CURRENT_TIMESTAMP(6)) "
							+ "FOR UPDATE",
					(result, row) -> result.getString(1), roomId, room.getCreatorAccountId());
			if (disconnectedCreator.isEmpty()) {
				continue;
			}
			String nextCreator = jdbc.query(
					"SELECT account_id FROM room_members WHERE room_id = ? "
							+ "AND left_at IS NULL AND connected = TRUE "
							+ "ORDER BY joined_at, account_id LIMIT 1 FOR UPDATE",
					result -> result.next() ? result.getString(1) : null, roomId);
			if (nextCreator == null) {
				closeLobby(room);
			} else {
				room.setCreatorAccountId(nextCreator);
			}
			room.touch(Instant.now());
			rooms.save(room);
			transfers.add(new CreatorTransfer(roomId, nextCreator));
		}
		return transfers;
	}

	private void closeLobby(Room room) {
		room.setStatus("CLOSED");
		jdbc.update("UPDATE room_members SET left_at = CURRENT_TIMESTAMP(6), connected = FALSE, "
				+ "disconnected_at = NULL WHERE room_id = ? AND left_at IS NULL", room.getId());
	}

	private boolean isLobbyExpired(Room room) {
		Boolean expired = jdbc.queryForObject(
				"SELECT expires_at <= CURRENT_TIMESTAMP(6) OR created_at <= "
						+ "TIMESTAMPADD(HOUR, -?, CURRENT_TIMESTAMP(6)) "
						+ "FROM rooms WHERE id = ? AND status = 'LOBBY'",
				Boolean.class, LOBBY_MAX_LIFETIME_HOURS, room.getId());
		return Boolean.TRUE.equals(expired);
	}

	private void touchLobby(Room room, Instant now) {
		room.touch(now);
		room.setExpiresAt(now.plusSeconds(LOBBY_INACTIVITY_SECONDS));
	}

	@Transactional(readOnly = true)
	public Map<String, Object> snapshot(String accountId, String roomId) {
		Integer member = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
				Integer.class, roomId, accountId);
		if (member == null || member != 1) {
			throw new IllegalArgumentException("Account is not an active room member");
		}
		return snapshotForBroadcast(roomId);
	}

	@Transactional(readOnly = true)
	public Map<String, Object> snapshotForBroadcast(String roomId) {
		return jdbc.query("SELECT r.id, r.status, r.creator_account_id FROM rooms r WHERE r.id = ?",
				result -> {
					if (!result.next()) {
						throw new IllegalArgumentException("Room was not found");
					}
					Map<String, Object> snapshot = new LinkedHashMap<>();
					snapshot.put("roomId", result.getString("id"));
					snapshot.put("status", result.getString("status"));
					snapshot.put("creatorAccountId", result.getString("creator_account_id"));
					snapshot.put("players", jdbc.query(
							"SELECT rm.account_id, rm.seat_number, rm.ready_state, rm.connected, "
									+ "pp.display_name FROM room_members rm JOIN player_profiles pp "
									+ "ON pp.account_id = rm.account_id WHERE rm.room_id = ? "
									+ "AND rm.left_at IS NULL ORDER BY rm.seat_number",
							(player, row) -> Map.of(
									"accountId", player.getString("account_id"),
									"seatNumber", player.getInt("seat_number"),
									"ready", player.getBoolean("ready_state"),
									"connected", player.getBoolean("connected"),
									"displayName", player.getString("display_name")),
							roomId));
					snapshot.put("rematchOffer", jdbc.query(
							"SELECT id, match_id, requester_account_id, expires_at FROM rematch_offers "
									+ "WHERE active_room_id = ? AND status = 'OPEN'",
							offer -> {
								if (!offer.next()) {
									return null;
								}
								Map<String, Object> rematchOffer = new LinkedHashMap<>();
								String offerId = offer.getString("id");
								rematchOffer.put("offerId", offerId);
								rematchOffer.put("matchId", offer.getString("match_id"));
								rematchOffer.put("requesterAccountId", offer.getString("requester_account_id"));
								rematchOffer.put("expiresAt", offer.getTimestamp("expires_at").toInstant().toString());
								rematchOffer.put("acceptedAccountIds", jdbc.query(
										"SELECT account_id FROM rematch_offer_participants "
												+ "WHERE offer_id = ? AND accepted_at IS NOT NULL "
												+ "ORDER BY seat_number",
										(accepted, row) -> accepted.getString("account_id"), offerId));
								return rematchOffer;
							},
							roomId));
					return snapshot;
				},
				roomId);
	}

	private String generateCode() {
		char[] alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
		StringBuilder code = new StringBuilder(6);
		for (int index = 0; index < 6; index++) {
			code.append(alphabet[random.nextInt(alphabet.length)]);
		}
		return code.toString();
	}

	private String randomToken() {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private byte[] sha256(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		} catch (Exception exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	public record CreatorTransfer(String roomId, String creatorAccountId) {}

	public static final class RoomExpiredException extends IllegalStateException {
		public RoomExpiredException() {
			super("This room has expired");
		}
	}
}
