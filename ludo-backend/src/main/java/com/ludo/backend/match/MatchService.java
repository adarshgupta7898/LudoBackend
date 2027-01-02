package com.ludo.backend.match;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ludo.backend.engine.BoardColor;
import com.ludo.backend.engine.GameState;
import com.ludo.backend.engine.GamePhase;
import com.ludo.backend.engine.LudoEngine;
import com.ludo.backend.engine.MoveResult;
import com.ludo.backend.engine.NormalBot;
import com.ludo.backend.engine.PlayerConfig;
import com.ludo.backend.engine.PlayerType;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MatchService {
	private final MatchRepository matches;
	private final MatchCommandRepository commands;
	private final ObjectMapper objectMapper;
	private final JdbcTemplate jdbc;
	private final SecureRandom dice = new SecureRandom();

	public MatchService(MatchRepository matches, MatchCommandRepository commands, ObjectMapper objectMapper,
			JdbcTemplate jdbc) {
		this.matches = matches;
		this.commands = commands;
		this.objectMapper = objectMapper;
		this.jdbc = jdbc;
	}

	@Transactional
	public MatchDtos.MatchResponse start(String roomId, String requesterId) {
		var room = jdbc.query("SELECT creator_account_id, status, "
						+ "(expires_at <= CURRENT_TIMESTAMP(6) OR created_at <= "
						+ "TIMESTAMPADD(HOUR, -2, CURRENT_TIMESTAMP(6))) AS expired "
						+ "FROM rooms WHERE id = ? FOR UPDATE",
				result -> result.next()
						? new RoomStartRow(result.getString("creator_account_id"), result.getString("status"),
								result.getBoolean("expired"))
						: null, roomId);
		if (room == null || !"LOBBY".equals(room.status()) || room.expired()) {
			throw new IllegalArgumentException("Room is not an active lobby");
		}
		if (!room.creatorAccountId().equals(requesterId)) {
			throw new IllegalArgumentException("Only the room creator may start the match");
		}
		List<RoomPlayer> playersInRoom = jdbc.query(
				"SELECT rm.account_id, rm.seat_number, pp.display_name FROM room_members rm "
						+ "JOIN player_profiles pp ON pp.account_id = rm.account_id "
						+ "WHERE rm.room_id = ? AND rm.left_at IS NULL ORDER BY rm.seat_number",
				(result, row) -> new RoomPlayer(result.getString("account_id"),
						result.getInt("seat_number"), result.getString("display_name")), roomId);
		List<RoomPlayer> readyConnected = jdbc.query(
				"SELECT rm.account_id, rm.seat_number, pp.display_name FROM room_members rm "
						+ "JOIN player_profiles pp ON pp.account_id = rm.account_id "
						+ "WHERE rm.room_id = ? AND rm.left_at IS NULL AND rm.ready_state = TRUE "
						+ "AND rm.connected = TRUE ORDER BY rm.seat_number",
				(result, row) -> new RoomPlayer(result.getString("account_id"),
						result.getInt("seat_number"), result.getString("display_name")), roomId);
		if (playersInRoom.size() < 2 || playersInRoom.size() > 4
				|| playersInRoom.size() != readyConnected.size()) {
			throw new IllegalStateException("All 2–4 room members must be connected and ready");
		}
		BoardColor[] colors = { BoardColor.RED, BoardColor.BLUE, BoardColor.YELLOW, BoardColor.GREEN };
		if (readyConnected.size() == 2) {
			colors = new BoardColor[] { BoardColor.RED, BoardColor.YELLOW };
		}
		BoardColor[] seatColors = colors;
		List<PlayerConfig> players = readyConnected.stream()
				.map(player -> new PlayerConfig(player.accountId(), seatColors[player.seatNumber()],
						PlayerType.HUMAN, player.displayName()))
				.toList();
		int starting = dice.nextInt(players.size());
		GameState state = LudoEngine.createGame(players, players.get(starting).id());
		Instant now = Instant.now();
		Match match = new Match(UUID.randomUUID().toString(), roomId,
				state.currentPlayer(), serialize(state), now);
		matches.saveAndFlush(match);
		for (RoomPlayer player : readyConnected) {
			BoardColor color = seatColors[player.seatNumber()];
			jdbc.update("INSERT INTO match_participants "
							+ "(match_id, account_id, seat_number, player_colour, control_mode, display_name_snapshot) "
							+ "VALUES (?, ?, ?, ?, 'HUMAN', ?)",
					match.getId(), player.accountId(), player.seatNumber(), color.name(), player.displayName());
		}
		jdbc.update("UPDATE rooms SET status = 'IN_MATCH' WHERE id = ?", roomId);
		jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
						+ "VALUES (?, ?, 'MATCH_CREATED', ?, ?)",
				UUID.randomUUID().toString(), match.getId(), match.getStateVersion(), serialize(state));
		return new MatchDtos.MatchResponse(match.getId(), match.getStateVersion(),
				match.getPhase(), match.getGameStateJson());
	}

	@Transactional
	public MatchDtos.MatchResponse command(String accountId, String matchId, MatchDtos.CommandRequest request) {
		Match match = matches.lockById(matchId).orElseThrow();
		Integer participant = jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants WHERE match_id = ? AND account_id = ?",
				Integer.class, matchId, accountId);
		if (participant == null || participant == 0) {
			throw new IllegalArgumentException("Account is not a participant in this match");
		}

		var duplicate = commands.findByMatchIdAndCommandId(matchId, request.commandId());
		if (duplicate.isPresent()) {
			if (!duplicate.get().getAccountId().equals(accountId)) {
				throw new IllegalArgumentException("Command ID belongs to another account");
			}
			return new MatchDtos.MatchResponse(matchId, match.getStateVersion(), match.getPhase(),
					match.getGameStateJson());
		}
		if (request.stateVersion() != match.getStateVersion()) {
			throw new IllegalStateException("Stale match state version");
		}

		GameState state = deserialize(match.getGameStateJson());
		if (!state.currentPlayer().equals(accountId)) {
			throw new IllegalArgumentException("It is not this player's turn");
		}
		String controlMode = jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ?",
				String.class, matchId, accountId);
		if (!"HUMAN".equals(controlMode)) {
			throw new IllegalArgumentException("This seat is bot-controlled; reclaim is required");
		}
		if (!match.getPhase().equals(state.phase().name())) {
			throw new IllegalStateException("Persisted match phase does not match game state");
		}
		GameState nextState;
		if ("ROLL".equalsIgnoreCase(request.commandType())) {
			if (state.phase() != com.ludo.backend.engine.GamePhase.ROLL) {
				throw new IllegalArgumentException("A roll is not legal in the current phase");
			}
			nextState = LudoEngine.roll(state, 1 + dice.nextInt(6));
			if (nextState.phase() == com.ludo.backend.engine.GamePhase.MOVE
					&& nextState.legalMoves().size() == 1) {
				nextState = LudoEngine.applyMove(nextState, nextState.legalMoves().get(0).tokenId()).state();
			}
		} else if ("MOVE".equalsIgnoreCase(request.commandType())) {
			if (request.payload() == null || request.payload().isBlank()) {
				throw new IllegalArgumentException("MOVE payload requires tokenId");
			}
			MoveResult result = LudoEngine.applyMove(state, request.payload().trim());
			if (!result.accepted()) {
				throw new IllegalArgumentException("Illegal token move");
			}
			nextState = result.state();
		} else {
			throw new IllegalArgumentException("Unsupported match command");
		}

		String serializedState = serialize(nextState);
		Instant now = Instant.now();
		Instant deadline = deadlineFor(nextState, matchId, now);
		match.applyState(nextState.currentPlayer(), nextState.phase().name(), serializedState, deadline);
		match.incrementStateVersion();
		jdbc.update("UPDATE match_participants SET missed_turns = 0 WHERE match_id = ? AND account_id = ?",
				matchId, accountId);
		if (nextState.winner() != null) {
			completeMatch(match, nextState, now);
		}
		matches.save(match);
		MatchCommand command = new MatchCommand(matchId, request.commandId(), accountId,
				request.commandType(), request.stateVersion(), match.getGameStateJson(), Instant.now());
		commands.save(command);
		String eventType = "MOVE".equalsIgnoreCase(request.commandType()) ? "MOVE_ACCEPTED" : "DICE_ROLLED";
		jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
						+ "VALUES (?, ?, ?, ?, ?)",
				UUID.randomUUID().toString(), matchId, eventType, match.getStateVersion(), serializedState);
		if (nextState.winner() != null) {
			jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
							+ "VALUES (?, ?, 'MATCH_ENDED', ?, ?)",
					UUID.randomUUID().toString(), matchId, match.getStateVersion(), serializedState);
		}
		return new MatchDtos.MatchResponse(matchId, match.getStateVersion(), match.getPhase(),
				match.getGameStateJson());
	}

	@Transactional
	public MatchDtos.MatchResponse expireTimer(String matchId) {
		Match match = matches.lockById(matchId).orElseThrow();
		Instant now = Instant.now();
		if (match.getTurnDeadlineAt() == null || match.getTurnDeadlineAt().isAfter(now)
				|| !("ROLL".equals(match.getPhase()) || "MOVE".equals(match.getPhase()))) {
			return null;
		}
		GameState state = deserialize(match.getGameStateJson());
		String timedOutPlayer = state.currentPlayer();
		String controlMode = jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ? FOR UPDATE",
				String.class, matchId, timedOutPlayer);
		GameState nextState;
		if (state.phase() == GamePhase.ROLL && "BOT".equals(controlMode)) {
			nextState = LudoEngine.roll(state, dice.nextInt(6) + 1);
			if (nextState.phase() == GamePhase.MOVE && nextState.legalMoves().size() == 1) {
				nextState = LudoEngine.applyMove(nextState, nextState.legalMoves().get(0).tokenId()).state();
			}
		} else if (state.phase() == GamePhase.ROLL) {
			nextState = LudoEngine.passTurn(state, timedOutPlayer, state.turnNumber(), "Roll timer expired");
		} else if (state.phase() == GamePhase.MOVE) {
			var choice = NormalBot.chooseNormalMove(state)
					.orElseThrow(() -> new IllegalStateException("Move timer expired without a legal move"));
			MoveResult result = LudoEngine.applyMove(state, choice.tokenId());
			if (!result.accepted()) {
				throw new IllegalStateException("Normal bot selected an illegal move");
			}
			nextState = result.state();
		} else {
			throw new IllegalStateException("Persisted timer phase is invalid");
		}
		int updatedMissedTurns = 0;
		if ("HUMAN".equals(controlMode)) {
			Integer missedTurns = jdbc.queryForObject(
					"SELECT missed_turns FROM match_participants WHERE match_id = ? AND account_id = ?",
					Integer.class, matchId, timedOutPlayer);
			if (missedTurns == null) {
				throw new IllegalStateException("Timed-out player is not a match participant");
			}
			updatedMissedTurns = missedTurns + 1;
			jdbc.update("UPDATE match_participants SET missed_turns = ? "
					+ "WHERE match_id = ? AND account_id = ?",
					updatedMissedTurns, matchId, timedOutPlayer);
		}

		String stateJson = serialize(nextState);
		Instant deadline = deadlineFor(nextState, matchId, now);
		match.applyState(nextState.currentPlayer(), nextState.phase().name(), stateJson, deadline);
		match.incrementStateVersion();
		if (nextState.winner() != null) {
			completeMatch(match, nextState, now);
		}
		matches.save(match);
		String eventType = "BOT".equals(controlMode)
				? "BOT_ACTION"
				: "MOVE".equals(state.phase().name()) ? "MOVE_TIMEOUT" : "ROLL_TIMEOUT";
		jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
						+ "VALUES (?, ?, ?, ?, ?)",
				UUID.randomUUID().toString(), matchId, eventType, match.getStateVersion(), stateJson);
		if (nextState.winner() != null) {
			jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
							+ "VALUES (?, ?, 'MATCH_ENDED', ?, ?)",
					UUID.randomUUID().toString(), matchId, match.getStateVersion(), stateJson);
		}
		return response(match);
	}

	public List<String> dueTimerMatchIds(Instant now) {
		return matches.findTop100ByTurnDeadlineAtLessThanEqualAndPhaseInOrderByTurnDeadlineAt(
						now, List.of("ROLL", "MOVE"))
				.stream()
				.map(Match::getId)
				.toList();
	}

	@Transactional
	public void markDisconnected(String roomId, String accountId) {
		jdbc.update("UPDATE match_participants mp JOIN matches m ON m.id = mp.match_id "
						+ "SET mp.disconnected_at = COALESCE(mp.disconnected_at, CURRENT_TIMESTAMP(6)) "
						+ "WHERE m.room_id = ? AND mp.account_id = ? AND m.phase IN ('ROLL', 'MOVE')",
				roomId, accountId);
	}

	@Transactional
	public MatchDtos.MatchResponse reclaim(String roomId, String accountId) {
		Match match = activeMatchForRoom(roomId);
		match = matches.lockById(match.getId()).orElseThrow();
		Integer eligible = jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants WHERE match_id = ? AND account_id = ? "
						+ "AND original_human = TRUE AND deliberately_left = FALSE",
				Integer.class, match.getId(), accountId);
		if (eligible == null || eligible != 1 || "GAME_OVER".equals(match.getPhase())
				|| "ABANDONED".equals(match.getPhase())) {
			throw new IllegalArgumentException("This seat is not eligible to reclaim");
		}
		jdbc.update("UPDATE match_participants SET control_mode = 'HUMAN', disconnected_at = NULL, "
						+ "missed_turns = 0 WHERE match_id = ? AND account_id = ?",
				match.getId(), accountId);
		if (accountId.equals(match.getCurrentPlayerId())) {
			match.setTurnDeadlineAt(Instant.now().plusSeconds(30));
		}
		match.cancelAbandonment(Instant.now());
		match.incrementStateVersion();
		matches.save(match);
		appendEvent(match, "PLAYER_RECLAIMED", match.getGameStateJson());
		return response(match);
	}

	@Transactional
	public MatchDtos.MatchResponse leaveMatch(String roomId, String accountId) {
		Match match = activeMatchForRoom(roomId);
		match = matches.lockById(match.getId()).orElseThrow();
		int updated = jdbc.update("UPDATE match_participants SET control_mode = 'BOT', "
						+ "disconnected_at = CURRENT_TIMESTAMP(6), deliberately_left = TRUE "
						+ "WHERE match_id = ? AND account_id = ? AND original_human = TRUE "
						+ "AND deliberately_left = FALSE",
				match.getId(), accountId);
		if (updated != 1) {
			throw new IllegalArgumentException("Player cannot leave this match");
		}
		match.incrementStateVersion();
		Integer remainingHumans = jdbc.queryForObject(
				"SELECT COUNT(*) FROM match_participants WHERE match_id = ? "
						+ "AND original_human = TRUE AND deliberately_left = FALSE",
				Integer.class, match.getId());
		if (remainingHumans != null && remainingHumans == 0) {
			match.abandon(Instant.now());
		}
		matches.save(match);
		appendEvent(match, remainingHumans != null && remainingHumans == 0
				? "MATCH_ABANDONED" : "PLAYER_LEFT", match.getGameStateJson());
		return response(match);
	}

	@Transactional
	public void anonymizeParticipant(String accountId) {
		List<String> matchIds = jdbc.query(
				"SELECT match_id FROM match_participants WHERE account_id = ?",
				(result, row) -> result.getString(1), accountId);
		for (String matchId : matchIds) {
			Match match = matches.lockById(matchId).orElse(null);
			if (match == null) {
				continue;
			}
			GameState state = deserialize(match.getGameStateJson());
			List<PlayerConfig> anonymizedPlayers = state.players().stream()
					.map(player -> player.id().equals(accountId)
							? new PlayerConfig(player.id(), player.color(), player.type(), "Deleted player")
							: player)
					.toList();
			if (!anonymizedPlayers.equals(state.players())) {
				match.setGameStateJson(serialize(new GameState(anonymizedPlayers, state.tokens(),
						state.currentPlayer(), state.phase(), state.diceValue(), state.legalMoves(),
						state.consecutiveSixes(), state.turnNumber(), state.winner(), state.message())));
				matches.save(match);
			}
			jdbc.update("UPDATE match_events SET payload_json = "
							+ "REPLACE(CAST(payload_json AS CHAR), ?, 'deleted-player') WHERE match_id = ?",
					accountId, matchId);
			String displayName = currentDisplayName(accountId);
			if (!displayName.isBlank()) {
				jdbc.update("UPDATE match_events SET payload_json = "
								+ "REPLACE(CAST(payload_json AS CHAR), ?, 'Deleted player') WHERE match_id = ?",
						displayName, matchId);
			}
		}
		jdbc.update("UPDATE rematch_offer_participants SET display_name_snapshot = 'Deleted player' "
				+ "WHERE account_id = ?", accountId);
	}

	@Transactional
	public void recordRematchLapsed(String matchId, String offerId) {
		Match match = matches.lockById(matchId).orElse(null);
		if (match == null) {
			return;
		}
		match.incrementStateVersion();
		matches.save(match);
		appendEvent(match, "REMATCH_LAPSED", "{\"offerId\":\"" + offerId + "\"}");
	}

	private String currentDisplayName(String accountId) {
		return jdbc.query("SELECT display_name FROM player_profiles WHERE account_id = ?",
				result -> result.next() ? result.getString(1) : "", accountId);
	}

	@Transactional
	public MatchDtos.MatchResponse takeOverDisconnectedSeat(String matchId, String accountId) {
		Match match = matches.lockById(matchId).orElse(null);
		if (match == null || !("ROLL".equals(match.getPhase()) || "MOVE".equals(match.getPhase()))) {
			return null;
		}
		int updated = jdbc.update("UPDATE match_participants SET control_mode = 'BOT' "
						+ "WHERE match_id = ? AND account_id = ? AND original_human = TRUE "
						+ "AND deliberately_left = FALSE AND control_mode = 'HUMAN' "
						+ "AND disconnected_at <= TIMESTAMPADD(SECOND, -60, CURRENT_TIMESTAMP(6))",
				matchId, accountId);
		if (updated != 1) {
			return null;
		}
		if (accountId.equals(match.getCurrentPlayerId())) {
			match.setTurnDeadlineAt(Instant.now().plusSeconds(1));
		}
		match.incrementStateVersion();
		matches.save(match);
		appendEvent(match, "BOT_TAKEOVER", match.getGameStateJson());
		return response(match);
	}

	public List<DisconnectedSeat> dueDisconnectedSeats() {
		return jdbc.query("SELECT mp.match_id, mp.account_id FROM match_participants mp "
						+ "JOIN matches m ON m.id = mp.match_id WHERE m.phase IN ('ROLL', 'MOVE') "
						+ "AND mp.control_mode = 'HUMAN' AND mp.deliberately_left = FALSE "
						+ "AND mp.disconnected_at <= TIMESTAMPADD(SECOND, -60, CURRENT_TIMESTAMP(6)) "
						+ "ORDER BY mp.disconnected_at LIMIT 100",
				(result, row) -> new DisconnectedSeat(result.getString("match_id"),
						result.getString("account_id")));
	}

	@Transactional
	public List<LifecycleUpdate> updateAbandonmentCountdowns() {
		List<LifecycleUpdate> updates = new java.util.ArrayList<>();
		List<String> activeMatchIds = jdbc.query(
				"SELECT id FROM matches WHERE phase IN ('ROLL', 'MOVE') "
						+ "ORDER BY started_at LIMIT 100",
				(result, row) -> result.getString("id"));
		for (String matchId : activeMatchIds) {
			Match match = matches.lockById(matchId).orElse(null);
			if (match == null || !("ROLL".equals(match.getPhase()) || "MOVE".equals(match.getPhase()))) {
				continue;
			}
			Integer connectedController = jdbc.queryForObject(
					"SELECT COUNT(*) FROM match_participants mp JOIN matches m ON m.id = mp.match_id "
							+ "JOIN room_members rm ON rm.room_id = m.room_id AND rm.account_id = mp.account_id "
							+ "WHERE mp.match_id = ? AND mp.original_human = TRUE "
							+ "AND mp.control_mode = 'HUMAN' AND mp.deliberately_left = FALSE "
							+ "AND rm.connected = TRUE AND rm.left_at IS NULL",
					Integer.class, matchId);
			Integer withinGrace = jdbc.queryForObject(
					"SELECT COUNT(*) FROM match_participants WHERE match_id = ? "
							+ "AND original_human = TRUE AND deliberately_left = FALSE "
							+ "AND disconnected_at > TIMESTAMPADD(SECOND, -60, CURRENT_TIMESTAMP(6))",
					Integer.class, matchId);
			boolean shouldAbandonCountdown = (connectedController == null || connectedController == 0)
					&& (withinGrace == null || withinGrace == 0);
			if (!shouldAbandonCountdown) {
				if (match.getAbandonmentDeadlineAt() != null) {
					match.cancelAbandonment(Instant.now());
					match.incrementStateVersion();
					matches.save(match);
					appendEvent(match, "ABANDONMENT_CANCELLED", match.getGameStateJson());
					updates.add(new LifecycleUpdate(match.getRoomId(), "ABANDONMENT_CANCELLED", response(match)));
				}
				continue;
			}
			Instant now = Instant.now();
			if (match.getAbandonmentDeadlineAt() == null) {
				match.pauseForAbandonment(now);
				match.incrementStateVersion();
				matches.save(match);
				appendEvent(match, "ABANDONMENT_STARTED", match.getGameStateJson());
				updates.add(new LifecycleUpdate(match.getRoomId(), "ABANDONMENT_STARTED", response(match)));
			} else if (!match.getAbandonmentDeadlineAt().isAfter(now)) {
				match.abandon(now);
				match.incrementStateVersion();
				matches.save(match);
				appendEvent(match, "MATCH_ABANDONED", match.getGameStateJson());
				updates.add(new LifecycleUpdate(match.getRoomId(), "MATCH_ABANDONED", response(match)));
			}
		}
		return updates;
	}

	@Transactional(readOnly = true)
	public MatchDtos.MatchResponse snapshotForRoom(String roomId, String accountId) {
		return jdbc.query("SELECT m.id, m.state_version, m.phase, m.game_state_json "
						+ "FROM matches m JOIN match_participants mp ON mp.match_id = m.id "
						+ "JOIN room_members rm ON rm.room_id = m.room_id AND rm.account_id = mp.account_id "
						+ "WHERE m.room_id = ? AND mp.account_id = ? AND rm.left_at IS NULL "
						+ "AND m.phase NOT IN ('GAME_OVER', 'ABANDONED') "
						+ "ORDER BY m.started_at DESC LIMIT 1",
				result -> result.next()
						? new MatchDtos.MatchResponse(result.getString("id"), result.getLong("state_version"),
								result.getString("phase"), result.getString("game_state_json"))
						: null,
				roomId, accountId);
	}

	@Transactional(readOnly = true)
	public MatchDtos.MatchResponse latestSnapshotForRoom(String roomId) {
		return jdbc.query("SELECT id, state_version, phase, game_state_json FROM matches "
						+ "WHERE room_id = ? ORDER BY started_at DESC LIMIT 1",
				result -> result.next()
						? new MatchDtos.MatchResponse(result.getString("id"), result.getLong("state_version"),
								result.getString("phase"), result.getString("game_state_json"))
						: null,
				roomId);
	}

	@Transactional(readOnly = true)
	public String roomIdForMatch(String matchId) {
		return jdbc.queryForObject("SELECT room_id FROM matches WHERE id = ?", String.class, matchId);
	}

	public boolean isBotControlled(String matchId, String accountId) {
		String controlMode = jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ?",
				String.class, matchId, accountId);
		return "BOT".equals(controlMode);
	}

	public String currentPlayer(String stateJson) {
		return deserialize(stateJson).currentPlayer();
	}

	private Instant deadlineFor(GameState state, String matchId, Instant now) {
		if (state.phase() == GamePhase.GAME_OVER) {
			return null;
		}
		String nextControl = jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ?",
				String.class, matchId, state.currentPlayer());
		return now.plusSeconds("BOT".equals(nextControl) ? 1 : 30);
	}

	private void completeMatch(Match match, GameState state, Instant endedAt) {
		String winnerControl = jdbc.queryForObject(
				"SELECT control_mode FROM match_participants WHERE match_id = ? AND account_id = ?",
				String.class, match.getId(), state.winner());
		boolean botWin = "BOT".equals(winnerControl);
		match.end(botWin ? "BOT_WIN" : state.winner(), endedAt);
		jdbc.update("UPDATE rooms SET rematch_request_until = ? WHERE id = ? AND status = 'IN_MATCH'",
				java.sql.Timestamp.from(endedAt.plusSeconds(5 * 60)), match.getRoomId());
		Integer duration = jdbc.queryForObject(
				"SELECT GREATEST(0, TIMESTAMPDIFF(SECOND, started_at, ?)) FROM matches WHERE id = ?",
				Integer.class, java.sql.Timestamp.from(endedAt), match.getId());
		List<ParticipantResult> participants = jdbc.query(
				"SELECT account_id, player_colour, display_name_snapshot FROM match_participants "
						+ "WHERE match_id = ? AND original_human = TRUE AND account_id IS NOT NULL",
				(result, row) -> new ParticipantResult(result.getString("account_id"),
						result.getString("player_colour"), result.getString("display_name_snapshot")),
				match.getId());
		for (ParticipantResult participant : participants) {
			boolean won = !botWin && participant.accountId().equals(state.winner());
			String outcome = botWin ? "BOT_WIN" : won ? "WIN" : "LOSS";
			jdbc.update("INSERT INTO match_history "
							+ "(match_id, account_id, result, player_colour, duration_seconds, played_at, display_name_snapshot) "
							+ "VALUES (?, ?, ?, ?, ?, ?, ?)",
					match.getId(), participant.accountId(), outcome, participant.colour(),
					duration == null ? 0 : duration, java.sql.Timestamp.from(endedAt),
					participant.displayName());
			jdbc.update("INSERT INTO player_statistics (account_id, played, won, lost) VALUES (?, 1, ?, ?) "
							+ "ON DUPLICATE KEY UPDATE played = played + 1, won = won + VALUES(won), "
							+ "lost = lost + VALUES(lost)",
					participant.accountId(), won ? 1 : 0, won ? 0 : 1);
		}
	}

	private Match activeMatchForRoom(String roomId) {
		return jdbc.query("SELECT id FROM matches WHERE room_id = ? AND phase IN ('ROLL', 'MOVE') "
						+ "ORDER BY started_at DESC LIMIT 1",
				result -> {
					if (!result.next()) {
						throw new IllegalArgumentException("Room has no active match");
					}
					return matches.findById(result.getString("id")).orElseThrow();
				},
				roomId);
		}

	private MatchDtos.MatchResponse response(Match match) {
		return new MatchDtos.MatchResponse(match.getId(), match.getStateVersion(),
				match.getPhase(), match.getGameStateJson());
	}

	private void appendEvent(Match match, String eventType, String payload) {
		jdbc.update("INSERT INTO match_events (id, match_id, event_type, state_version, payload_json) "
						+ "VALUES (?, ?, ?, ?, ?)",
				UUID.randomUUID().toString(), match.getId(), eventType,
				match.getStateVersion(), payload);
	}

	private record RoomStartRow(String creatorAccountId, String status, boolean expired) {}
	private record RoomPlayer(String accountId, int seatNumber, String displayName) {}
	private record ParticipantResult(String accountId, String colour, String displayName) {}
	public record DisconnectedSeat(String matchId, String accountId) {}
	public record LifecycleUpdate(String roomId, String eventType, MatchDtos.MatchResponse response) {}

	private String serialize(GameState state) {
		try {
			return objectMapper.writeValueAsString(state);
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("Could not serialize authoritative match state", exception);
		}
	}

	private GameState deserialize(String json) {
		try {
			return objectMapper.readValue(json, GameState.class);
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("Could not restore authoritative match state", exception);
		}
	}
}
