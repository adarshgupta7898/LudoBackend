package com.ludo.backend.match;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ludo.backend.engine.BoardColor;
import com.ludo.backend.engine.GameState;
import com.ludo.backend.engine.LudoEngine;
import com.ludo.backend.engine.PlayerConfig;
import com.ludo.backend.engine.PlayerType;
import com.ludo.backend.rooms.RoomRepository;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RematchService {
	private static final long OFFER_LIFETIME_SECONDS = 60;

	private final JdbcTemplate jdbc;
	private final MatchRepository matches;
	private final RoomRepository rooms;
	private final RematchClientCompatibility compatibility;
	private final ObjectMapper objectMapper;
	private final SecureRandom random = new SecureRandom();

	public RematchService(JdbcTemplate jdbc, MatchRepository matches, RoomRepository rooms,
			RematchClientCompatibility compatibility, ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.matches = matches;
		this.rooms = rooms;
		this.compatibility = compatibility;
		this.objectMapper = objectMapper;
	}

	@Transactional
	public RematchCommandResult request(String accountId, String matchId, String commandId,
			long stateVersion, String clientVersion) {
		compatibility.requireSupported(clientVersion);
		Match match = matches.lockById(matchId).orElseThrow(
				() -> new RematchCommandException("REMATCH_UNAVAILABLE"));
		var room = rooms.lockById(match.getRoomId()).orElseThrow(
				() -> new RematchCommandException("REMATCH_UNAVAILABLE"));
		DuplicateCommand duplicate = findDuplicate(matchId, commandId, accountId, "REMATCH_REQUEST");
		if (duplicate != null) {
			return duplicateResult(room.getId(), match, duplicate.offerId());
		}
		requireCurrentVersion(match, stateVersion);
		requireLatestCompletedMatch(match, room.getStatus());
		requireEligibleOriginalsPresent(matchId);
		requireMatchParticipant(matchId, accountId);
		requireActiveConnectedMember(match.getRoomId(), accountId);

		String existingOfferId = jdbc.query("SELECT id FROM rematch_offers "
						+ "WHERE active_room_id = ? FOR UPDATE",
				result -> result.next() ? result.getString(1) : null, match.getRoomId());
		if (existingOfferId != null) {
			OfferRow existing = lockOffer(existingOfferId);
			if (existing == null || !existing.matchId().equals(matchId)) {
				throw new IllegalStateException("Active room rematch offer does not match the latest match");
			}
			recordCommand(matchId, commandId, accountId, "REMATCH_REQUEST", stateVersion, existingOfferId);
			return result(room.getId(), match, "REMATCH_OFFERED", existingOfferId, false, null);
		}

		Integer requestWindowOpen = jdbc.queryForObject("SELECT COUNT(*) FROM rooms WHERE id = ? "
						+ "AND rematch_request_until > CURRENT_TIMESTAMP(6)",
				Integer.class, room.getId());
		if (requestWindowOpen == null || requestWindowOpen != 1) {
			throw new RematchCommandException("REMATCH_WINDOW_CLOSED");
		}

		Instant now = Instant.now();
		String offerId = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO rematch_offers "
						+ "(id, room_id, match_id, requester_account_id, status, active_room_id, expires_at) "
						+ "VALUES (?, ?, ?, ?, 'OPEN', ?, ?)",
				offerId, room.getId(), matchId, accountId, room.getId(),
				Timestamp.from(now.plusSeconds(OFFER_LIFETIME_SECONDS)));
		List<OfferParticipant> participants = loadEligibleParticipants(matchId);
		if (participants.isEmpty()) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		for (OfferParticipant participant : participants) {
			jdbc.update("INSERT INTO rematch_offer_participants "
							+ "(offer_id, account_id, seat_number, player_colour, display_name_snapshot, accepted_at) "
							+ "VALUES (?, ?, ?, ?, ?, ?)",
					offerId, participant.accountId(), participant.seatNumber(), participant.playerColour(),
					participant.displayName(), participant.accountId().equals(accountId)
							? Timestamp.from(now) : null);
		}
		match.incrementStateVersion();
		matches.save(match);
		appendEvent(match, "REMATCH_OFFERED", Map.of("offerId", offerId, "expiresAt", now.plusSeconds(
				OFFER_LIFETIME_SECONDS).toString()));
		recordCommand(matchId, commandId, accountId, "REMATCH_REQUEST", stateVersion, offerId);
		return result(room.getId(), match, "REMATCH_OFFERED", offerId, false, null);
	}

	@Transactional
	public RematchCommandResult accept(String accountId, String offerId, String commandId,
			long stateVersion, String clientVersion) {
		compatibility.requireSupported(clientVersion);
		String matchId = matchIdForOffer(offerId);
		Match match = matches.lockById(matchId).orElseThrow(
				() -> new RematchCommandException("REMATCH_UNAVAILABLE"));
		var room = rooms.lockById(match.getRoomId()).orElseThrow(
				() -> new RematchCommandException("REMATCH_UNAVAILABLE"));
		DuplicateCommand duplicate = findDuplicate(matchId, commandId, accountId, "REMATCH_ACCEPT");
		if (duplicate != null) {
			return duplicateResult(room.getId(), match, duplicate.offerId());
		}
		requireCurrentVersion(match, stateVersion);
		OfferRow offer = lockOffer(offerId);
		if (offer == null || !offer.matchId().equals(matchId) || !offer.roomId().equals(room.getId())) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		if ("ACCEPTED".equals(offer.status())) {
			requireOfferParticipant(offerId, accountId);
			recordCommand(matchId, commandId, accountId, "REMATCH_ACCEPT", stateVersion, offerId);
			return result(room.getId(), match, "REMATCH_ACCEPTED", offerId, true,
					responseForNewMatch(offer.newMatchId()));
		}
		if (!"OPEN".equals(offer.status())) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		if (isOfferExpired(offer.id())) {
			lapse(match, room.getId(), offer);
			recordCommand(matchId, commandId, accountId, "REMATCH_ACCEPT", stateVersion, offerId);
			return result(room.getId(), match, "REMATCH_LAPSED", offerId, false, null);
		}
		requireOfferParticipant(offerId, accountId);
		requireActiveConnectedMember(room.getId(), accountId);
		requireEligibleOriginalsPresent(matchId);

		boolean alreadyAccepted = isAccepted(offerId, accountId);
		if (!alreadyAccepted) {
			jdbc.update("UPDATE rematch_offer_participants SET accepted_at = CURRENT_TIMESTAMP(6) "
							+ "WHERE offer_id = ? AND account_id = ? AND accepted_at IS NULL",
					offerId, accountId);
		}
		recordCommand(matchId, commandId, accountId, "REMATCH_ACCEPT", stateVersion, offerId);

		if (allAccepted(offerId) && allEligibleParticipantsConnected(offerId, matchId)) {
			MatchDtos.MatchResponse newMatch = createRematch(match, room.getId(), offer);
			return result(room.getId(), match, "REMATCH_ACCEPTED", offerId, false, newMatch);
		}
		if (!alreadyAccepted) {
			match.incrementStateVersion();
			matches.save(match);
			appendEvent(match, "REMATCH_ACCEPTED", Map.of("offerId", offerId, "accountId", accountId));
		}
		return result(room.getId(), match, "REMATCH_ACCEPTED", offerId, alreadyAccepted, null);
	}

	@Transactional
	public RematchCommandResult decline(String accountId, String offerId, String commandId, long stateVersion) {
		String matchId = matchIdForOffer(offerId);
		Match match = matches.lockById(matchId).orElseThrow(
				() -> new RematchCommandException("REMATCH_UNAVAILABLE"));
		var room = rooms.lockById(match.getRoomId()).orElseThrow(
				() -> new RematchCommandException("REMATCH_UNAVAILABLE"));
		DuplicateCommand duplicate = findDuplicate(matchId, commandId, accountId, "REMATCH_DECLINE");
		if (duplicate != null) {
			return duplicateResult(room.getId(), match, duplicate.offerId());
		}
		requireCurrentVersion(match, stateVersion);
		OfferRow offer = lockOffer(offerId);
		if (offer == null || !offer.matchId().equals(matchId) || !offer.roomId().equals(room.getId())) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		if ("DECLINED".equals(offer.status()) && accountId.equals(offer.declinedByAccountId())) {
			recordCommand(matchId, commandId, accountId, "REMATCH_DECLINE", stateVersion, offerId);
			return result(room.getId(), match, "REMATCH_DECLINED", offerId, true, null);
		}
		if (!"OPEN".equals(offer.status())) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		requireOfferParticipant(offerId, accountId);
		requireActiveConnectedMember(room.getId(), accountId);
		if (isOfferExpired(offer.id())) {
			lapse(match, room.getId(), offer);
			recordCommand(matchId, commandId, accountId, "REMATCH_DECLINE", stateVersion, offerId);
			return result(room.getId(), match, "REMATCH_LAPSED", offerId, false, null);
		}
		jdbc.update("UPDATE rematch_offers SET status = 'DECLINED', active_room_id = NULL, "
						+ "declined_by_account_id = ? WHERE id = ? AND status = 'OPEN'",
				accountId, offerId);
		closeRoom(room.getId());
		match.incrementStateVersion();
		matches.save(match);
		appendEvent(match, "REMATCH_DECLINED", Map.of("offerId", offerId, "accountId", accountId));
		recordCommand(matchId, commandId, accountId, "REMATCH_DECLINE", stateVersion, offerId);
		return result(room.getId(), match, "REMATCH_DECLINED", offerId, false, null);
	}

	@Transactional
	public void recoverAfterRestart() {
		jdbc.update("UPDATE rematch_offers SET expires_at = "
						+ "TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)) "
						+ "WHERE status = 'OPEN'",
				OFFER_LIFETIME_SECONDS);
	}

	@Transactional
	public List<RematchUpdate> processExpiredOffers() {
		List<OfferPointer> due = jdbc.query(
				"SELECT id, match_id FROM rematch_offers WHERE status = 'OPEN' "
						+ "AND expires_at <= CURRENT_TIMESTAMP(6) ORDER BY expires_at LIMIT 100",
				(result, row) -> new OfferPointer(result.getString("id"), result.getString("match_id")));
		List<RematchUpdate> updates = new ArrayList<>();
		for (OfferPointer pointer : due) {
			Match match = matches.lockById(pointer.matchId()).orElse(null);
			if (match == null) {
				continue;
			}
			var room = rooms.lockById(match.getRoomId()).orElse(null);
			if (room == null) {
				continue;
			}
			OfferRow offer = lockOffer(pointer.offerId());
			if (offer == null || !"OPEN".equals(offer.status()) || !isOfferExpired(offer.id())) {
				continue;
			}
			lapse(match, room.getId(), offer);
			updates.add(new RematchUpdate(room.getId(), match.getId(), match.getStateVersion(),
					"REMATCH_LAPSED", null, false));
		}
		return updates;
	}

	@Transactional
	public List<RematchUpdate> processExpiredRequestWindows() {
		List<MatchPointer> due = jdbc.query(
				"SELECT r.id AS room_id, m.id AS match_id FROM rooms r "
						+ "JOIN matches m ON m.room_id = r.id AND m.phase = 'GAME_OVER' "
						+ "WHERE r.status = 'IN_MATCH' AND r.rematch_request_until <= CURRENT_TIMESTAMP(6) "
						+ "AND NOT EXISTS (SELECT 1 FROM matches newer WHERE newer.room_id = m.room_id "
						+ "AND newer.started_at > m.started_at) "
						+ "AND NOT EXISTS (SELECT 1 FROM rematch_offers o "
						+ "WHERE o.active_room_id = r.id AND o.status = 'OPEN') "
						+ "ORDER BY r.rematch_request_until LIMIT 100",
				(result, row) -> new MatchPointer(result.getString("room_id"), result.getString("match_id")));
		List<RematchUpdate> updates = new ArrayList<>();
		for (MatchPointer pointer : due) {
			Match match = matches.lockById(pointer.matchId()).orElse(null);
			if (match == null) {
				continue;
			}
			var room = rooms.lockById(pointer.roomId()).orElse(null);
			if (room == null || !"IN_MATCH".equals(room.getStatus())
					|| hasActiveOffer(pointer.roomId())
					|| isRequestWindowOpen(pointer.roomId())
					|| !isLatestMatch(pointer.roomId(), pointer.matchId())) {
				continue;
			}
			closeRoom(pointer.roomId());
			match.incrementStateVersion();
			matches.save(match);
			appendEvent(match, "REMATCH_WINDOW_CLOSED", Map.of("roomId", pointer.roomId()));
			updates.add(new RematchUpdate(pointer.roomId(), match.getId(), match.getStateVersion(),
					"ROOM_SNAPSHOT", null, true));
		}
		return updates;
	}

	private void requireLatestCompletedMatch(Match match, String roomStatus) {
		if (!"IN_MATCH".equals(roomStatus) || !"GAME_OVER".equals(match.getPhase())
				|| match.getEndedAt() == null || !isLatestMatch(match.getRoomId(), match.getId())) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
	}

	private boolean isLatestMatch(String roomId, String matchId) {
		String latest = jdbc.query("SELECT id FROM matches WHERE room_id = ? "
						+ "ORDER BY started_at DESC LIMIT 1",
				result -> result.next() ? result.getString(1) : null, roomId);
		return matchId.equals(latest);
	}

	private void requireEligibleOriginalsPresent(String matchId) {
		Integer invalid = jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants mp LEFT JOIN room_members rm "
						+ "ON rm.room_id = (SELECT room_id FROM matches WHERE id = mp.match_id) "
						+ "AND rm.account_id = mp.account_id WHERE mp.match_id = ? "
						+ "AND mp.original_human = TRUE AND (mp.account_id IS NULL "
						+ "OR mp.deliberately_left = TRUE OR rm.account_id IS NULL "
						+ "OR rm.left_at IS NOT NULL OR rm.connected = FALSE)",
				Integer.class, matchId);
		Integer participants = jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants WHERE match_id = ? "
						+ "AND original_human = TRUE AND account_id IS NOT NULL",
				Integer.class, matchId);
		if (participants == null || participants < 2 || invalid == null || invalid != 0) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
	}

	private void requireActiveConnectedMember(String roomId, String accountId) {
		Integer count = jdbc.queryForObject(
				"SELECT COUNT(*) FROM room_members WHERE room_id = ? AND account_id = ? "
						+ "AND left_at IS NULL AND connected = TRUE",
				Integer.class, roomId, accountId);
		if (count == null || count != 1) {
			throw new RematchCommandException("PLAYER_DISCONNECTED");
		}
	}

	private void requireMatchParticipant(String matchId, String accountId) {
		Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM match_participants "
				+ "WHERE match_id = ? AND account_id = ? AND original_human = TRUE "
				+ "AND deliberately_left = FALSE",
				Integer.class, matchId, accountId);
		if (count == null || count != 1) {
			throw new RematchCommandException("PLAYER_NOT_ELIGIBLE");
		}
	}

	private List<OfferParticipant> loadEligibleParticipants(String matchId) {
		return jdbc.query("SELECT mp.account_id, mp.seat_number, mp.player_colour, "
						+ "mp.display_name_snapshot FROM match_participants mp "
						+ "WHERE mp.match_id = ? AND mp.original_human = TRUE "
						+ "AND mp.account_id IS NOT NULL ORDER BY mp.seat_number",
				(result, row) -> new OfferParticipant(result.getString("account_id"),
						result.getInt("seat_number"), result.getString("player_colour"),
						result.getString("display_name_snapshot")),
				matchId);
	}

	private boolean isAccepted(String offerId, String accountId) {
		Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM rematch_offer_participants "
				+ "WHERE offer_id = ? AND account_id = ? AND accepted_at IS NOT NULL",
				Integer.class, offerId, accountId);
		return count != null && count == 1;
	}

	private boolean allAccepted(String offerId) {
		Integer pending = jdbc.queryForObject("SELECT COUNT(*) FROM rematch_offer_participants "
						+ "WHERE offer_id = ? AND accepted_at IS NULL",
				Integer.class, offerId);
		return pending != null && pending == 0;
	}

	private boolean allEligibleParticipantsConnected(String offerId, String matchId) {
		Integer disconnected = jdbc.queryForObject(
				"SELECT COUNT(*) FROM rematch_offer_participants op "
						+ "LEFT JOIN match_participants mp ON mp.match_id = ? AND mp.account_id = op.account_id "
						+ "JOIN rematch_offers o ON o.id = op.offer_id "
						+ "LEFT JOIN room_members rm ON rm.room_id = o.room_id AND rm.account_id = op.account_id "
						+ "WHERE op.offer_id = ? AND (mp.account_id IS NULL OR mp.deliberately_left = TRUE "
						+ "OR rm.left_at IS NOT NULL "
						+ "OR rm.connected = FALSE OR rm.account_id IS NULL)",
				Integer.class, matchId, offerId);
		return disconnected != null && disconnected == 0;
	}

	private void requireOfferParticipant(String offerId, String accountId) {
		Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM rematch_offer_participants "
				+ "WHERE offer_id = ? AND account_id = ?", Integer.class, offerId, accountId);
		if (count == null || count != 1) {
			throw new RematchCommandException("PLAYER_NOT_ELIGIBLE");
		}
	}

	private MatchDtos.MatchResponse createRematch(Match previousMatch, String roomId, OfferRow offer) {
		List<OfferParticipant> participants = jdbc.query(
				"SELECT account_id, seat_number, player_colour, display_name_snapshot "
						+ "FROM rematch_offer_participants WHERE offer_id = ? ORDER BY seat_number",
				(result, row) -> new OfferParticipant(result.getString("account_id"),
						result.getInt("seat_number"), result.getString("player_colour"),
						result.getString("display_name_snapshot")),
				offer.id());
		List<PlayerConfig> players = participants.stream()
				.map(participant -> new PlayerConfig(participant.accountId(),
						BoardColor.valueOf(participant.playerColour()), PlayerType.HUMAN,
						participant.displayName()))
				.toList();
		String startingPlayer = players.get(random.nextInt(players.size())).id();
		GameState state = LudoEngine.createGame(players, startingPlayer);
		Instant now = Instant.now();
		String stateJson = serialize(state);
		Match newMatch = new Match(UUID.randomUUID().toString(), roomId,
				state.currentPlayer(), stateJson, now);
		matches.saveAndFlush(newMatch);
		for (OfferParticipant participant : participants) {
			jdbc.update("INSERT INTO match_participants "
							+ "(match_id, account_id, seat_number, player_colour, control_mode, "
							+ "missed_turns, disconnected_at, deliberately_left, original_human, display_name_snapshot) "
							+ "VALUES (?, ?, ?, ?, 'HUMAN', 0, NULL, FALSE, TRUE, ?)",
					newMatch.getId(), participant.accountId(), participant.seatNumber(),
					participant.playerColour(), participant.displayName());
		}
		jdbc.update("UPDATE rematch_offers SET status = 'ACCEPTED', active_room_id = NULL, new_match_id = ? "
						+ "WHERE id = ? AND status = 'OPEN'",
				newMatch.getId(), offer.id());
		jdbc.update("UPDATE rooms SET rematch_request_until = NULL WHERE id = ?", roomId);
		previousMatch.incrementStateVersion();
		matches.save(previousMatch);
		appendEvent(previousMatch, "REMATCH_ACCEPTED", Map.of("offerId", offer.id(),
				"newMatchId", newMatch.getId()));
		jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
						+ "VALUES (?, ?, 'MATCH_CREATED', ?, ?)",
				UUID.randomUUID().toString(), newMatch.getId(), newMatch.getStateVersion(), stateJson);
		return new MatchDtos.MatchResponse(newMatch.getId(), newMatch.getStateVersion(),
				newMatch.getPhase(), newMatch.getGameStateJson());
	}

	private void lapse(Match match, String roomId, OfferRow offer) {
		jdbc.update("UPDATE rematch_offers SET status = 'LAPSED', active_room_id = NULL "
						+ "WHERE id = ? AND status = 'OPEN'",
				offer.id());
		closeRoom(roomId);
		match.incrementStateVersion();
		matches.save(match);
		appendEvent(match, "REMATCH_LAPSED", Map.of("offerId", offer.id()));
	}

	private void closeRoom(String roomId) {
		jdbc.update("UPDATE rooms SET status = 'CLOSED', rematch_request_until = NULL WHERE id = ?", roomId);
		jdbc.update("UPDATE room_members SET left_at = COALESCE(left_at, CURRENT_TIMESTAMP(6)), "
						+ "connected = FALSE, disconnected_at = NULL WHERE room_id = ? AND left_at IS NULL",
				roomId);
	}

	private boolean hasActiveOffer(String roomId) {
		Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM rematch_offers "
				+ "WHERE active_room_id = ? AND status = 'OPEN'", Integer.class, roomId);
		return count != null && count > 0;
	}

	private boolean isOfferExpired(String offerId) {
		Boolean expired = jdbc.queryForObject("SELECT expires_at <= CURRENT_TIMESTAMP(6) "
				+ "FROM rematch_offers WHERE id = ?", Boolean.class, offerId);
		return Boolean.TRUE.equals(expired);
	}

	private boolean isRequestWindowOpen(String roomId) {
		Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM rooms WHERE id = ? "
						+ "AND rematch_request_until > CURRENT_TIMESTAMP(6)",
				Integer.class, roomId);
		return count != null && count == 1;
	}

	private String matchIdForOffer(String offerId) {
		if (offerId == null || offerId.isBlank()) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		String matchId = jdbc.query("SELECT match_id FROM rematch_offers WHERE id = ?",
				result -> result.next() ? result.getString(1) : null, offerId);
		if (matchId == null) {
			throw new RematchCommandException("REMATCH_UNAVAILABLE");
		}
		return matchId;
	}

	private OfferRow lockOffer(String offerId) {
		return jdbc.query("SELECT id, room_id, match_id, requester_account_id, status, expires_at, "
						+ "declined_by_account_id, new_match_id FROM rematch_offers WHERE id = ? FOR UPDATE",
				result -> result.next()
						? new OfferRow(result.getString("id"), result.getString("room_id"),
								result.getString("match_id"), result.getString("requester_account_id"),
								result.getString("status"), result.getTimestamp("expires_at").toInstant(),
								result.getString("declined_by_account_id"), result.getString("new_match_id"))
						: null,
				offerId);
	}

	private DuplicateCommand findDuplicate(String matchId, String commandId, String accountId, String type) {
		DuplicateCommand duplicate = jdbc.query(
				"SELECT account_id, command_type, offer_id FROM rematch_commands "
						+ "WHERE match_id = ? AND command_id = ?",
				result -> result.next()
						? new DuplicateCommand(result.getString("account_id"), result.getString("command_type"),
								result.getString("offer_id"))
						: null,
				matchId, commandId);
		if (duplicate != null && (!accountId.equals(duplicate.accountId())
				|| !type.equals(duplicate.commandType()))) {
			throw new RematchCommandException("COMMAND_ID_REUSED");
		}
		return duplicate;
	}

	private RematchCommandResult duplicateResult(String roomId, Match match, String offerId) {
		OfferRow offer = offerId == null ? null : lockOffer(offerId);
		String event = offer == null ? "REMATCH_LAPSED"
				: switch (offer.status()) {
					case "OPEN" -> "REMATCH_OFFERED";
					case "DECLINED" -> "REMATCH_DECLINED";
					case "ACCEPTED" -> "REMATCH_ACCEPTED";
					default -> "REMATCH_LAPSED";
				};
		return result(roomId, match, event, offerId, true,
				offer != null && "ACCEPTED".equals(offer.status())
						? responseForNewMatch(offer.newMatchId()) : null);
	}

	private MatchDtos.MatchResponse responseForNewMatch(String matchId) {
		if (matchId == null) {
			return null;
		}
		Match match = matches.findById(matchId).orElseThrow(
				() -> new IllegalStateException("Accepted rematch has no persisted match"));
		return new MatchDtos.MatchResponse(match.getId(), match.getStateVersion(),
				match.getPhase(), match.getGameStateJson());
	}

	private void recordCommand(String matchId, String commandId, String accountId,
			String type, long stateVersion, String offerId) {
		jdbc.update("INSERT INTO rematch_commands "
						+ "(match_id, command_id, account_id, command_type, state_version, offer_id) "
						+ "VALUES (?, ?, ?, ?, ?, ?)",
				matchId, commandId, accountId, type, stateVersion, offerId);
	}

	private void requireCurrentVersion(Match match, long supplied) {
		if (match.getStateVersion() != supplied) {
			throw new RematchCommandException("STALE_OR_ILLEGAL_STATE");
		}
	}

	private RematchCommandResult result(String roomId, Match match, String event,
			String offerId, boolean duplicate, MatchDtos.MatchResponse newMatch) {
		return new RematchCommandResult(roomId, match.getId(), match.getStateVersion(),
				event, offerId, duplicate, newMatch);
	}

	private void appendEvent(Match match, String eventType, Object payload) {
		jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
						+ "VALUES (?, ?, ?, ?, ?)",
				UUID.randomUUID().toString(), match.getId(), eventType,
				match.getStateVersion(), serialize(payload));
	}

	private String serialize(Object value) {
		try {
			return objectMapper.writeValueAsString(value);
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("Could not serialize rematch state", exception);
		}
	}

	public record RematchCommandResult(String roomId, String matchId, long stateVersion,
			String eventName, String offerId, boolean duplicate, MatchDtos.MatchResponse newMatch) {}
	public record RematchUpdate(String roomId, String matchId, long stateVersion,
			String eventName, MatchDtos.MatchResponse newMatch, boolean roomSnapshotOnly) {}
	private record OfferParticipant(String accountId, int seatNumber, String playerColour, String displayName) {}
	private record OfferPointer(String offerId, String matchId) {}
	private record MatchPointer(String roomId, String matchId) {}
	private record DuplicateCommand(String accountId, String commandType, String offerId) {}
	private record OfferRow(String id, String roomId, String matchId, String requesterAccountId,
			String status, Instant expiresAt, String declinedByAccountId, String newMatchId) {}

	public static final class RematchCommandException extends RuntimeException {
		private final String code;

		public RematchCommandException(String code) {
			super("Rematch command was rejected");
			this.code = code;
		}

		public String code() {
			return code;
		}
	}
}
