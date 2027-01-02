package com.ludo.backend.identity;

import com.ludo.backend.match.MatchService;
import com.ludo.backend.rooms.RoomService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountDeletionTransaction {
	private static final String DELETED_PLAYER = "Deleted player";

	private final JdbcTemplate jdbc;
	private final RoomService rooms;
	private final MatchService matches;

	public AccountDeletionTransaction(JdbcTemplate jdbc, RoomService rooms, MatchService matches) {
		this.jdbc = jdbc;
		this.rooms = rooms;
		this.matches = matches;
	}

	@Transactional
	public DeletionResult delete(String accountId, byte[] codeHash, AppleRevocationService.Attempt revocation) {
		AccountRow account = jdbc.query(
				"SELECT account_kind, deleted_at FROM accounts WHERE id = ? FOR UPDATE",
				result -> result.next()
						? new AccountRow(result.getString("account_kind"), result.getTimestamp("deleted_at") != null)
						: null,
				accountId);
		if (account == null || account.deleted()) {
			return new DeletionResult(false, List.of());
		}
		if (codeHash != null) {
			String validCode = jdbc.query(
					"SELECT id FROM account_deletion_codes WHERE account_id = ? "
							+ "AND verification_code_hash = ? AND consumed_at IS NULL "
							+ "AND expires_at > CURRENT_TIMESTAMP(6) LIMIT 1 FOR UPDATE",
					result -> result.next() ? result.getString(1) : null, accountId, codeHash);
			if (validCode == null || !"GUEST".equals(account.kind())) {
				return new DeletionResult(false, List.of());
			}
			jdbc.update("UPDATE account_deletion_codes SET consumed_at = CURRENT_TIMESTAMP(6) "
					+ "WHERE account_id = ? AND verification_code_hash = ? AND consumed_at IS NULL",
					accountId, codeHash);
		}

		List<ActiveRoom> activeRooms = jdbc.query(
				"SELECT rm.room_id, r.status FROM room_members rm JOIN rooms r ON r.id = rm.room_id "
						+ "WHERE rm.account_id = ? AND rm.left_at IS NULL AND r.status <> 'CLOSED'",
				(result, row) -> new ActiveRoom(result.getString("room_id"), result.getString("status")),
				accountId);
		List<String> changedRoomIds = new ArrayList<>();
		for (ActiveRoom activeRoom : activeRooms) {
			if ("LOBBY".equals(activeRoom.status())) {
				try {
					rooms.leave(accountId, activeRoom.roomId());
				} catch (RoomService.RoomExpiredException ignored) {
					// The expiry path already closes the lobby and releases its members.
				}
			} else {
				String activeMatchId = jdbc.query(
						"SELECT id FROM matches WHERE room_id = ? AND phase IN ('ROLL', 'MOVE') "
								+ "ORDER BY started_at DESC LIMIT 1",
						result -> result.next() ? result.getString(1) : null, activeRoom.roomId());
				if (activeMatchId != null) {
					matches.leaveMatch(activeRoom.roomId(), accountId);
				}
				jdbc.update("UPDATE room_members SET left_at = CURRENT_TIMESTAMP(6), connected = FALSE, "
								+ "disconnected_at = NULL, deliberately_left = TRUE "
								+ "WHERE room_id = ? AND account_id = ? AND left_at IS NULL",
						activeRoom.roomId(), accountId);
			}
			changedRoomIds.add(activeRoom.roomId());
		}

		lapseRematches(accountId, changedRoomIds);
		matches.anonymizeParticipant(accountId);
		jdbc.update("UPDATE match_history SET account_id = NULL, display_name_snapshot = ?, "
						+ "deidentified = TRUE WHERE account_id = ?",
				DELETED_PLAYER, accountId);
		jdbc.update("UPDATE match_participants mp JOIN matches m ON m.id = mp.match_id "
						+ "SET mp.display_name_snapshot = ?, "
						+ "mp.account_id = CASE WHEN m.phase IN ('ROLL', 'MOVE') THEN mp.account_id ELSE NULL END "
						+ "WHERE mp.account_id = ?",
				DELETED_PLAYER, accountId);
		jdbc.update("DELETE FROM match_commands WHERE account_id = ?", accountId);
		jdbc.update("DELETE FROM rematch_commands WHERE account_id = ?", accountId);
		jdbc.update("UPDATE rematch_offers SET requester_account_id = NULL "
						+ "WHERE requester_account_id = ?",
				accountId);
		jdbc.update("UPDATE rematch_offers SET declined_by_account_id = NULL "
						+ "WHERE declined_by_account_id = ?",
				accountId);
		jdbc.update("DELETE FROM rematch_offer_participants WHERE account_id = ?", accountId);
		jdbc.update("UPDATE moderation_reports SET reporter_account_id = NULL, details = NULL "
						+ "WHERE reporter_account_id = ?",
				accountId);
		jdbc.update("UPDATE moderation_reports SET reported_account_id = NULL, details = NULL "
						+ "WHERE reported_account_id = ?",
				accountId);
		jdbc.update("UPDATE moderation_reports SET reviewer_account_id = NULL "
				+ "WHERE reviewer_account_id = ?", accountId);
		jdbc.update("UPDATE admin_role_audit SET account_id = NULL WHERE account_id = ?", accountId);
		revokeAdminRole(accountId);
		jdbc.update("DELETE FROM player_blocks WHERE blocker_account_id = ? OR blocked_account_id = ?",
				accountId, accountId);
		jdbc.update("DELETE FROM player_statistics WHERE account_id = ?", accountId);
		jdbc.update("DELETE FROM player_profiles WHERE account_id = ?", accountId);
		jdbc.update("DELETE FROM provider_identities WHERE account_id = ?", accountId);
		jdbc.update("DELETE FROM auth_sessions WHERE account_id = ?", accountId);
		jdbc.update("DELETE FROM account_deletion_codes WHERE account_id = ?", accountId);
		jdbc.update("UPDATE accounts SET deleted_at = CURRENT_TIMESTAMP(6), updated_at = CURRENT_TIMESTAMP(6) "
				+ "WHERE id = ? AND deleted_at IS NULL", accountId);
		if (revocation != null) {
			jdbc.update("INSERT INTO provider_revocation_attempts "
							+ "(id, account_id, provider, status, failure_code) VALUES (?, ?, 'APPLE', ?, ?)",
					UUID.randomUUID().toString(), accountId, revocation.status(), revocation.failureCode());
		}
		return new DeletionResult(true, List.copyOf(changedRoomIds));
	}

	private void lapseRematches(String accountId, List<String> changedRoomIds) {
		List<RematchToLapse> offers = jdbc.query(
				"SELECT o.id, o.room_id, o.match_id FROM rematch_offers o "
						+ "WHERE o.status = 'OPEN' AND (o.requester_account_id = ? OR EXISTS "
						+ "(SELECT 1 FROM rematch_offer_participants p WHERE p.offer_id = o.id "
						+ "AND p.account_id = ?)) FOR UPDATE",
				(result, row) -> new RematchToLapse(
						result.getString("id"), result.getString("room_id"), result.getString("match_id")),
				accountId, accountId);
		for (RematchToLapse offer : offers) {
			jdbc.update("UPDATE rematch_offers SET status = 'LAPSED', active_room_id = NULL "
					+ "WHERE id = ? AND status = 'OPEN'", offer.id());
			jdbc.update("UPDATE rooms SET status = 'CLOSED', rematch_request_until = NULL WHERE id = ?",
					offer.roomId());
			jdbc.update("UPDATE room_members SET left_at = COALESCE(left_at, CURRENT_TIMESTAMP(6)), "
							+ "connected = FALSE, disconnected_at = NULL WHERE room_id = ?",
					offer.roomId());
			matches.recordRematchLapsed(offer.matchId(), offer.id());
			changedRoomIds.add(offer.roomId());
		}
	}

	private void revokeAdminRole(String accountId) {
		int updated = jdbc.update("UPDATE account_roles SET revoked_at = CURRENT_TIMESTAMP(6) "
						+ "WHERE account_id = ? AND role_code = 'ADMIN' AND revoked_at IS NULL",
				accountId);
		if (updated == 1) {
			jdbc.update("INSERT INTO admin_role_audit "
							+ "(id, account_id, role_code, action_code, operator_identity, reason) "
							+ "VALUES (?, NULL, 'ADMIN', 'REVOKED', 'SYSTEM_ACCOUNT_DELETION', "
							+ "'Account deletion revoked the account role')",
					UUID.randomUUID().toString());
		}
	}

	private record AccountRow(String kind, boolean deleted) {}
	private record ActiveRoom(String roomId, String status) {}
	private record RematchToLapse(String id, String roomId, String matchId) {}
	public record DeletionResult(boolean deleted, List<String> changedRoomIds) {}
}
