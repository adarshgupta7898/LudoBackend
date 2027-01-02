package com.ludo.backend.history;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlayerHistoryService {
	public record Opponent(String displayName, String colour) {}
	public record MatchHistory(String matchId, String result, String colour, Instant playedAt,
			int durationSeconds, List<Opponent> opponents) {}
	public record Statistics(int played, int won, int lost) {}

	private final JdbcTemplate jdbc;

	public PlayerHistoryService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Transactional(readOnly = true)
	public List<MatchHistory> history(String accountId) {
		List<HistoryRow> rows = jdbc.query(
				"SELECT match_id, result, player_colour, played_at, duration_seconds "
						+ "FROM match_history WHERE account_id = ? ORDER BY played_at DESC LIMIT 50",
				(result, row) -> new HistoryRow(result.getString("match_id"), result.getString("result"),
						result.getString("player_colour"), result.getTimestamp("played_at").toInstant(),
						result.getInt("duration_seconds")), accountId);
		return rows.stream().map(row -> {
			List<Opponent> opponents = jdbc.query(
					"SELECT CASE WHEN pb.blocked_account_id IS NOT NULL THEN 'Blocked player' "
							+ "ELSE mp.display_name_snapshot END AS display_name, mp.player_colour "
							+ "FROM match_participants mp LEFT JOIN player_blocks pb "
							+ "ON pb.blocker_account_id = ? AND pb.blocked_account_id = mp.account_id "
							+ "WHERE mp.match_id = ? AND (mp.account_id IS NULL OR mp.account_id <> ?) "
							+ "ORDER BY mp.seat_number",
					(result, index) -> new Opponent(result.getString("display_name"),
							result.getString("player_colour")),
					accountId, row.matchId(), accountId);
			return new MatchHistory(row.matchId(), row.result(), row.colour(),
					row.playedAt(), row.durationSeconds(), opponents);
		}).toList();
	}

	@Transactional(readOnly = true)
	public Statistics statistics(String accountId) {
		return jdbc.query("SELECT played, won, lost FROM player_statistics WHERE account_id = ?",
				result -> result.next()
						? new Statistics(result.getInt("played"), result.getInt("won"), result.getInt("lost"))
						: new Statistics(0, 0, 0),
				accountId);
	}

	private record HistoryRow(String matchId, String result, String colour,
			Instant playedAt, int durationSeconds) {}
}
