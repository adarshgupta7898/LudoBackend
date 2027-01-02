package com.ludo.backend.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ludo.backend.match.MatchDtos;
import com.ludo.backend.match.MatchService;
import com.ludo.backend.match.RematchClientCompatibility;
import com.ludo.backend.match.RematchService;
import com.ludo.backend.rooms.RoomService;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class RealtimeSocketHandler extends TextWebSocketHandler {
	private static final Logger LOGGER = LoggerFactory.getLogger(RealtimeSocketHandler.class);
	private static final int MAX_TEXT_BYTES = 16 * 1024;
	private static final long COMMAND_WINDOW_MILLIS = 1_000;
	private static final int MAX_COMMANDS_PER_WINDOW = 10;
	private static final long AUTH_TIMEOUT_MILLIS = 10_000;
	private static final long PONG_TIMEOUT_MILLIS = 60_000;

	private final RealtimeTicketService tickets;
	private final RoomService rooms;
	private final MatchService matches;
	private final RematchService rematches;
	private final ObjectMapper objectMapper;
	private final ConcurrentMap<String, Connection> accounts = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, ConcurrentSkipListSet<String>> roomSessionIds = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

	public RealtimeSocketHandler(RealtimeTicketService tickets, RoomService rooms, MatchService matches,
			RematchService rematches, ObjectMapper objectMapper) {
		this.tickets = tickets;
		this.rooms = rooms;
		this.matches = matches;
		this.rematches = rematches;
		this.objectMapper = objectMapper;
	}

	@Override
	public void afterConnectionEstablished(WebSocketSession session) {
		session.setTextMessageSizeLimit(MAX_TEXT_BYTES);
		sessions.put(session.getId(), session);
		session.getAttributes().put("openedAt", System.currentTimeMillis());
		session.getAttributes().put("lastPongAt", System.currentTimeMillis());
	}

	private void handleRematchResult(WebSocketSession session, Connection connection,
			RematchService.RematchCommandResult result) throws IOException {
		if (result.duplicate()) {
			sendRoomSnapshot(session, connection);
			MatchDtos.MatchResponse current = result.newMatch() != null
					? result.newMatch() : matches.snapshotForRoom(connection.roomId(), connection.accountId());
			if (current != null) {
				sendMatchSnapshot(session, connection.roomId(), current);
			}
			return;
		}
		broadcastRematchEvent(result.roomId(), result.matchId(), result.stateVersion(), result.eventName());
		if (result.newMatch() != null) {
			broadcastMatchSnapshot(result.roomId(), result.newMatch());
		}
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
		if (message.getPayloadLength() > MAX_TEXT_BYTES) {
			close(session, new CloseStatus(1009, "Message too large"));
			return;
		}
		Connection connection = connection(session);
		if (connection == null) {
			authenticate(session, message.getPayload());
			return;
		}
		if (accounts.get(connection.accountId()) != connection) {
			close(session, CloseStatus.POLICY_VIOLATION);
			return;
		}
		if (!tickets.isSessionActive(connection.accountId(), connection.sessionId())) {
			close(session, CloseStatus.POLICY_VIOLATION);
			return;
		}
		JsonNode frame;
		try {
			frame = objectMapper.readTree(message.getPayload());
		} catch (JsonProcessingException exception) {
			reject(session, connection, "INVALID_JSON");
			return;
		}
		processCommand(session, connection, frame);
	}

	public void broadcastRematchEvent(String roomId, String matchId, long stateVersion, String eventName) {
		ObjectNode snapshot = objectMapper.valueToTree(rooms.snapshotForBroadcast(roomId));
		broadcast(roomId, event(eventName, roomId, matchId, stateVersion, snapshot, null));
	}

	public void broadcastClosedRoomSnapshot(String roomId, String matchId, long stateVersion) {
		ObjectNode snapshot = objectMapper.valueToTree(rooms.snapshotForBroadcast(roomId));
		broadcast(roomId, event("ROOM_SNAPSHOT", roomId, matchId, stateVersion, snapshot, null));
	}

	@Override
	protected void handleBinaryMessage(WebSocketSession session, org.springframework.web.socket.BinaryMessage message) {
		close(session, CloseStatus.POLICY_VIOLATION);
	}

	@Override
	protected void handlePongMessage(WebSocketSession session, PongMessage message) {
		session.getAttributes().put("lastPongAt", System.currentTimeMillis());
	}

	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		sessions.remove(session.getId());
		Connection connection = connection(session);
		if (connection == null || !accounts.remove(connection.accountId(), connection)) {
			return;
		}
		removeFromRoom(connection);
		try {
			rooms.setConnected(connection.accountId(), connection.roomId(), false);
			matches.markDisconnected(connection.roomId(), connection.accountId());
			broadcastRoomEvent(connection.roomId(), "PLAYER_DISCONNECTED", connection.accountId());
		} catch (RuntimeException exception) {
			LOGGER.warn("WebSocket disconnect persistence failed ({})", exception.getClass().getSimpleName());
		}
	}

	@Override
	public void handleTransportError(WebSocketSession session, Throwable exception) {
		LOGGER.warn("WebSocket transport failed ({})", exception.getClass().getSimpleName());
		close(session, CloseStatus.SERVER_ERROR);
	}

	public void broadcastMatchSnapshot(String roomId, MatchDtos.MatchResponse response) {
		JsonNode snapshot = parseState(response.state());
		broadcast(roomId, event("MATCH_SNAPSHOT", roomId, response.matchId(),
				response.stateVersion(), snapshot, null));
	}

	public void closeAccountConnections(String accountId) {
		for (Connection connection : accounts.values()) {
			if (connection.accountId().equals(accountId)) {
				close(connection.session(), CloseStatus.POLICY_VIOLATION);
			}
		}
	}

	@Scheduled(fixedDelayString = "${ludo.realtime.heartbeat-ms:25000}")
	public void checkConnectionsAndSendHeartbeats() {
		long now = System.currentTimeMillis();
		for (WebSocketSession session : sessions.values()) {
			Connection connection = connection(session);
			long openedAt = (long) session.getAttributes().get("openedAt");
			if (connection == null && now - openedAt > AUTH_TIMEOUT_MILLIS) {
				close(session, CloseStatus.POLICY_VIOLATION);
				continue;
			}
			if (connection != null) {
				long lastPong = (long) session.getAttributes().get("lastPongAt");
				if (!tickets.isSessionActive(connection.accountId(), connection.sessionId())) {
					close(session, CloseStatus.POLICY_VIOLATION);
					continue;
				}
				if (now - lastPong > PONG_TIMEOUT_MILLIS) {
					close(session, CloseStatus.POLICY_VIOLATION);
					continue;
				}
				try {
					session.sendMessage(new PingMessage(ByteBuffer.allocate(0)));
				} catch (IOException exception) {
					LOGGER.warn("WebSocket heartbeat failed ({})", exception.getClass().getSimpleName());
					close(session, CloseStatus.SERVER_ERROR);
				}
			}
		}
	}

	private void authenticate(WebSocketSession session, String payload) throws IOException {
		try {
			JsonNode frame = objectMapper.readTree(payload);
			if (!"authenticate".equals(frame.path("type").asText())
					|| !frame.path("ticket").isTextual()) {
				close(session, CloseStatus.POLICY_VIOLATION);
				return;
			}
			RealtimeTicketService.TicketIdentity identity = tickets.consume(frame.path("ticket").asText());
			rooms.setConnected(identity.accountId(), identity.roomId(), true);
			String appVersion = frame.path("appVersion").isTextual()
					? frame.path("appVersion").asText() : null;
			Connection connection = new Connection(identity.accountId(), identity.sessionId(),
					identity.roomId(), appVersion, session);
			session.getAttributes().put("connection", connection);
			Connection previous = accounts.put(identity.accountId(), connection);
			addToRoom(connection);
			if (previous != null) {
				removeFromRoom(previous);
				close(previous.session(), CloseStatus.POLICY_VIOLATION);
			}
			sendRoomSnapshot(session, connection);
			broadcastRoomEvent(identity.roomId(), "PLAYER_CONNECTED", identity.accountId());
			MatchDtos.MatchResponse current = matches.snapshotForRoom(identity.roomId(), identity.accountId());
			if (current != null) {
				broadcastMatchSnapshot(identity.roomId(), current);
			}
		} catch (IllegalArgumentException exception) {
			LOGGER.info("WebSocket authentication rejected ({})", exception.getClass().getSimpleName());
			close(session, CloseStatus.POLICY_VIOLATION);
		} catch (JsonProcessingException exception) {
			close(session, CloseStatus.POLICY_VIOLATION);
		} catch (RuntimeException exception) {
			LOGGER.error("WebSocket authentication failed ({})", exception.getClass().getSimpleName());
			close(session, CloseStatus.SERVER_ERROR);
		}
	}

	private void processCommand(WebSocketSession session, Connection connection, JsonNode frame) throws IOException {
		if (!"command".equals(frame.path("type").asText())
				|| !frame.path("commandId").isTextual()
				|| !frame.path("stateVersion").canConvertToLong()
				|| !frame.path("roomId").isTextual()
				|| !frame.path("command").isTextual()) {
			reject(session, connection, "INVALID_COMMAND");
			return;
		}
		String commandId = frame.path("commandId").asText();
		try {
			if (commandId.length() != 36
					|| !UUID.fromString(commandId).toString().equalsIgnoreCase(commandId)) {
				reject(session, connection, "INVALID_COMMAND_ID");
				return;
			}
		} catch (IllegalArgumentException exception) {
			reject(session, connection, "INVALID_COMMAND_ID");
			return;
		}
		if (!connection.roomId().equals(frame.path("roomId").asText())
				|| !connection.allowCommand(System.currentTimeMillis())) {
			reject(session, connection, connection.roomId().equals(frame.path("roomId").asText())
					? "RATE_LIMITED" : "ROOM_NOT_AUTHORIZED");
			return;
		}
		String command = frame.path("command").asText();
		try {
			if ("JOIN_ROOM".equals(command)) {
				sendRoomSnapshot(session, connection);
				MatchDtos.MatchResponse current = matches.snapshotForRoom(connection.roomId(), connection.accountId());
				if (current != null) {
					sendMatchSnapshot(session, connection.roomId(), current);
				}
				return;
			}
			if ("I_AM_BACK".equals(command)) {
				MatchDtos.MatchResponse recovered = matches.reclaim(connection.roomId(), connection.accountId());
				broadcastMatchEvent(connection.roomId(), "PLAYER_RECLAIMED", recovered);
				return;
			}
			if ("LEAVE_MATCH".equals(command)) {
				MatchDtos.MatchResponse left = matches.leaveMatch(connection.roomId(), connection.accountId());
				broadcastMatchEvent(connection.roomId(),
						"ABANDONED".equals(left.phase()) ? "MATCH_ABANDONED" : "PLAYER_LEFT", left);
				return;
			}
			if ("REMATCH_REQUEST".equals(command)) {
				String matchId = frame.path("matchId").asText(null);
				if (matchId == null || matchId.isBlank()) {
					reject(session, connection, "INVALID_COMMAND");
					return;
				}
				RematchService.RematchCommandResult result = rematches.request(connection.accountId(),
						matchId, commandId, frame.path("stateVersion").asLong(), connection.appVersion());
				handleRematchResult(session, connection, result);
				return;
			}
			if ("REMATCH_ACCEPT".equals(command) || "REMATCH_DECLINE".equals(command)) {
				String offerId = frame.path("payload").path("offerId").asText(null);
				if (offerId == null || offerId.isBlank()) {
					reject(session, connection, "INVALID_COMMAND");
					return;
				}
				RematchService.RematchCommandResult result = "REMATCH_ACCEPT".equals(command)
						? rematches.accept(connection.accountId(), offerId, commandId,
								frame.path("stateVersion").asLong(), connection.appVersion())
						: rematches.decline(connection.accountId(), offerId, commandId,
								frame.path("stateVersion").asLong());
				handleRematchResult(session, connection, result);
				return;
			}
			if (!"ROLL".equals(command) && !"MOVE".equals(command)) {
				reject(session, connection, "UNSUPPORTED_COMMAND");
				return;
			}
			String matchId = frame.path("matchId").asText();
			MatchDtos.MatchResponse previous = matches.snapshotForRoom(connection.roomId(), connection.accountId());
			if (previous == null || !previous.matchId().equals(matchId)) {
				reject(session, connection, "MATCH_NOT_AUTHORIZED");
				return;
			}
			String tokenId = frame.path("payload").path("tokenId").asText(null);
			MatchDtos.CommandRequest request = new MatchDtos.CommandRequest(
					commandId, command, frame.path("stateVersion").asLong(), tokenId);
			MatchDtos.MatchResponse updated = matches.command(connection.accountId(), matchId, request);
			if (updated.stateVersion() == previous.stateVersion()) {
				sendMatchSnapshot(session, connection.roomId(), updated);
				return;
			}
			broadcastCommandEvents(connection.roomId(), matchId, command, previous, updated);
		} catch (RematchClientCompatibility.ClientVersionRejectedException exception) {
			reject(session, connection, exception.code());
		} catch (RematchService.RematchCommandException exception) {
			reject(session, connection, exception.code());
		} catch (IllegalArgumentException exception) {
			reject(session, connection, "INVALID_COMMAND");
		} catch (IllegalStateException exception) {
			reject(session, connection, "STALE_OR_ILLEGAL_STATE");
		} catch (RuntimeException exception) {
			LOGGER.error("WebSocket command failed ({})", exception.getClass().getSimpleName());
			reject(session, connection, "INTERNAL_ERROR");
		}
	}

	private void broadcastCommandEvents(String roomId, String matchId, String command,
			MatchDtos.MatchResponse previous, MatchDtos.MatchResponse updated) {
		JsonNode oldState = parseState(previous.state());
		JsonNode newState = parseState(updated.state());
		if ("ROLL".equals(command)) {
			broadcast(roomId, event("DICE_ROLLED", roomId, matchId,
					updated.stateVersion(), newState, null));
		}
		if (tokensMoved(oldState, newState)) {
			broadcast(roomId, event("TOKEN_MOVED", roomId, matchId,
					updated.stateVersion(), newState, null));
		}
		if (capturedToken(oldState, newState)) {
			broadcast(roomId, event("TOKEN_CAPTURED", roomId, matchId,
					updated.stateVersion(), newState, null));
		}
		if (!oldState.path("currentPlayer").asText().equals(newState.path("currentPlayer").asText())) {
			broadcast(roomId, event("TURN_CHANGED", roomId, matchId,
					updated.stateVersion(), newState, null));
		}
		if (newState.path("winner").isTextual()) {
			broadcast(roomId, event("MATCH_COMPLETED", roomId, matchId,
					updated.stateVersion(), newState, null));
		}
	}

	private boolean capturedToken(JsonNode before, JsonNode after) {
		JsonNode oldTokens = before.path("tokens");
		JsonNode newTokens = after.path("tokens");
		for (JsonNode oldToken : oldTokens) {
			if (oldToken.path("step").asInt(-2) < 0) {
				continue;
			}
			String tokenId = oldToken.path("id").asText();
			for (JsonNode newToken : newTokens) {
				if (tokenId.equals(newToken.path("id").asText())
						&& newToken.path("step").asInt(-2) == -1) {
					return true;
				}
			}
		}
		return false;
	}

	private boolean tokensMoved(JsonNode before, JsonNode after) {
		JsonNode oldTokens = before.path("tokens");
		JsonNode newTokens = after.path("tokens");
		for (JsonNode oldToken : oldTokens) {
			String tokenId = oldToken.path("id").asText();
			for (JsonNode newToken : newTokens) {
				if (tokenId.equals(newToken.path("id").asText())
						&& oldToken.path("step").asInt() != newToken.path("step").asInt()) {
					return true;
				}
			}
		}
		return false;
	}

	private void sendRoomSnapshot(WebSocketSession session, Connection connection) throws IOException {
		MatchDtos.MatchResponse latest = matches.latestSnapshotForRoom(connection.roomId());
		broadcastToSession(session, event("ROOM_SNAPSHOT", connection.roomId(),
				latest == null ? null : latest.matchId(), latest == null ? 0 : latest.stateVersion(),
				objectMapper.valueToTree(rooms.snapshot(connection.accountId(), connection.roomId())), null));
	}

	private void sendMatchSnapshot(WebSocketSession session, String roomId,
			MatchDtos.MatchResponse response) throws IOException {
		broadcastToSession(session, event("MATCH_SNAPSHOT", roomId, response.matchId(),
				response.stateVersion(), parseState(response.state()), null));
	}

	public void broadcastMatchEvent(String roomId, String eventName, MatchDtos.MatchResponse response) {
		broadcast(roomId, event(eventName, roomId, response.matchId(),
				response.stateVersion(), parseState(response.state()), null));
	}

	public void broadcastRoomEvent(String roomId, String eventName, String accountId) {
		try {
			ObjectNode snapshot = objectMapper.valueToTree(rooms.snapshot(accountId, roomId));
			MatchDtos.MatchResponse latest = matches.latestSnapshotForRoom(roomId);
			Connection connection = accounts.get(accountId);
			String excludedSessionId = "PLAYER_CONNECTED".equals(eventName) && connection != null
					? connection.session().getId() : null;
			broadcast(roomId, event(eventName, roomId,
					latest == null ? null : latest.matchId(), latest == null ? 0 : latest.stateVersion(),
					snapshot, null), excludedSessionId);
		} catch (RuntimeException exception) {
			LOGGER.warn("Could not encode room presence event ({})", exception.getClass().getSimpleName());
		}
	}

	private void reject(WebSocketSession session, Connection connection, String code) throws IOException {
		MatchDtos.MatchResponse current = matches.snapshotForRoom(connection.roomId(), connection.accountId());
		JsonNode snapshot = current == null ? null : parseState(current.state());
		long version = current == null ? 0 : current.stateVersion();
		String matchId = current == null ? null : current.matchId();
		broadcastToSession(session, event("COMMAND_REJECTED", connection.roomId(),
				matchId, version, snapshot, code));
	}

	private ObjectNode event(String name, String roomId, String matchId, long version,
			JsonNode snapshot, String code) {
		ObjectNode event = objectMapper.createObjectNode();
		event.put("type", "event");
		event.put("eventId", UUID.randomUUID().toString());
		event.put("stateVersion", version);
		event.put("roomId", roomId);
		if (matchId == null) event.putNull("matchId");
		else event.put("matchId", matchId);
		event.put("event", name);
		if (snapshot == null) event.putNull("snapshot");
		else event.set("snapshot", snapshot);
		if (code != null) event.put("code", code);
		return event;
	}

	private JsonNode parseState(String value) {
		try {
			return objectMapper.readTree(value);
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("Persisted match state is invalid JSON", exception);
		}
	}

	private void broadcast(String roomId, ObjectNode event) {
		broadcast(roomId, event, null);
	}

	private void broadcast(String roomId, ObjectNode event, String excludedSessionId) {
		ConcurrentSkipListSet<String> ids = roomSessionIds.get(roomId);
		if (ids == null) {
			return;
		}
		TextMessage message = new TextMessage(event.toString());
		for (String id : ids) {
			if (id.equals(excludedSessionId)) {
				continue;
			}
			WebSocketSession session = sessions.get(id);
			if (session == null || !session.isOpen()) {
				ids.remove(id);
				continue;
			}
			try {
				synchronized (session) {
					session.sendMessage(message);
				}
			} catch (IOException exception) {
				LOGGER.warn("WebSocket event delivery failed ({})", exception.getClass().getSimpleName());
				close(session, CloseStatus.SERVER_ERROR);
			}
		}
	}

	private void broadcastToSession(WebSocketSession session, ObjectNode event) throws IOException {
		synchronized (session) {
			session.sendMessage(new TextMessage(event.toString()));
		}
	}

	private Connection connection(WebSocketSession session) {
		return (Connection) session.getAttributes().get("connection");
	}

	private void removeFromRoom(Connection connection) {
		roomSessionIds.compute(connection.roomId(), (roomId, ids) -> {
			if (ids == null) {
				return null;
			}
			ids.remove(connection.session().getId());
			return ids.isEmpty() ? null : ids;
		});
	}

	private void addToRoom(Connection connection) {
		roomSessionIds.compute(connection.roomId(), (roomId, ids) -> {
			ConcurrentSkipListSet<String> current =
					ids == null ? new ConcurrentSkipListSet<>() : ids;
			current.add(connection.session().getId());
			return current;
		});
	}

	private void close(WebSocketSession session, CloseStatus status) {
		try {
			if (session.isOpen()) {
				session.close(status);
			}
		} catch (IOException exception) {
			LOGGER.debug("WebSocket close failed ({})", exception.getClass().getSimpleName());
		}
	}

	private static final class Connection {
		private final String accountId;
		private final String sessionId;
		private final String roomId;
		private final String appVersion;
		private final long connectedAt = System.currentTimeMillis();
		private final AtomicLong commandWindowStart = new AtomicLong(connectedAt);
		private final AtomicLong commandCount = new AtomicLong();
		private final WebSocketSession session;

		private Connection(String accountId, String sessionId, String roomId,
				String appVersion, WebSocketSession session) {
			this.accountId = accountId;
			this.sessionId = sessionId;
			this.roomId = roomId;
			this.appVersion = appVersion;
			this.session = session;
		}

		private String accountId() { return accountId; }
		private String sessionId() { return sessionId; }
		private String roomId() { return roomId; }
		private String appVersion() { return appVersion; }
		private WebSocketSession session() { return session; }

		private boolean allowCommand(long now) {
			long window = commandWindowStart.get();
			if (now - window >= COMMAND_WINDOW_MILLIS
					&& commandWindowStart.compareAndSet(window, now)) {
				commandCount.set(0);
			}
			return commandCount.incrementAndGet() <= MAX_COMMANDS_PER_WINDOW;
		}
	}
}
