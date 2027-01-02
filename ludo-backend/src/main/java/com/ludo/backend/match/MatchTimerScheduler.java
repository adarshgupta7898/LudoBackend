package com.ludo.backend.match;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import com.ludo.backend.realtime.RealtimeSocketHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "ludo.match.timers.enabled", havingValue = "true", matchIfMissing = true)
public class MatchTimerScheduler {
	private final MatchService matches;
	private final MatchRepository matchRepository;
	private final JdbcTemplate jdbc;
	private final RealtimeSocketHandler realtime;
	private final RematchService rematches;
	private final AtomicBoolean recoveryComplete = new AtomicBoolean();

	public MatchTimerScheduler(MatchService matches, MatchRepository matchRepository, JdbcTemplate jdbc,
			RealtimeSocketHandler realtime, RematchService rematches) {
		this.matches = matches;
		this.matchRepository = matchRepository;
		this.jdbc = jdbc;
		this.realtime = realtime;
		this.rematches = rematches;
	}

	@EventListener(ApplicationReadyEvent.class)
	@Transactional
	public void recoverAfterRestart() {
		jdbc.update("UPDATE room_members SET connected = FALSE, "
				+ "disconnected_at = CURRENT_TIMESTAMP(6) WHERE connected = TRUE");
		jdbc.update("UPDATE match_participants SET disconnected_at = CURRENT_TIMESTAMP(6) "
				+ "WHERE match_id IN "
				+ "(SELECT id FROM matches WHERE phase IN ('ROLL', 'MOVE'))");
		jdbc.update("UPDATE matches SET turn_deadline_at = "
						+ "TIMESTAMPADD(SECOND, 60, CURRENT_TIMESTAMP(6)), "
						+ "abandonment_deadline_at = NULL, paused_turn_deadline_at = NULL "
						+ "WHERE phase IN ('ROLL', 'MOVE')");
		rematches.recoverAfterRestart();
		recoveryComplete.set(true);
	}

	@Scheduled(fixedDelayString = "${ludo.match.timer-poll-ms:1000}")
	public void processExpiredTimers() {
		if (!recoveryComplete.get()) {
			return;
		}
		for (RematchService.RematchUpdate update : rematches.processExpiredOffers()) {
			realtime.broadcastRematchEvent(update.roomId(), update.matchId(),
					update.stateVersion(), update.eventName());
		}
		for (RematchService.RematchUpdate update : rematches.processExpiredRequestWindows()) {
			realtime.broadcastClosedRoomSnapshot(update.roomId(), update.matchId(), update.stateVersion());
		}
		for (MatchService.DisconnectedSeat seat : matches.dueDisconnectedSeats()) {
			MatchDtos.MatchResponse response = matches.takeOverDisconnectedSeat(seat.matchId(), seat.accountId());
			if (response != null) {
				realtime.broadcastMatchEvent(matches.roomIdForMatch(seat.matchId()), "BOT_TAKEOVER", response);
			}
		}
		for (MatchService.LifecycleUpdate update : matches.updateAbandonmentCountdowns()) {
			realtime.broadcastMatchEvent(update.roomId(), update.eventType(), update.response());
		}
		for (Match match : matchRepository
				.findTop100ByTurnDeadlineAtLessThanEqualAndPhaseInOrderByTurnDeadlineAt(
						Instant.now(), java.util.List.of("ROLL", "MOVE"))) {
			String currentPlayer = match.getCurrentPlayerId();
			boolean botAction = matches.isBotControlled(match.getId(), currentPlayer);
			MatchDtos.MatchResponse response = matches.expireTimer(match.getId());
			if (response != null) {
				if ("GAME_OVER".equals(response.phase())) {
					realtime.broadcastMatchEvent(match.getRoomId(), "MATCH_COMPLETED", response);
				} else {
					if (botAction) {
						realtime.broadcastMatchEvent(match.getRoomId(), "BOT_ACTION", response);
					}
					if (!currentPlayer.equals(matches.currentPlayer(response.state()))) {
						realtime.broadcastMatchEvent(match.getRoomId(), "TURN_CHANGED", response);
					}
					realtime.broadcastMatchEvent(match.getRoomId(), "TIMER_UPDATED", response);
				}
			}
		}
	}
}
