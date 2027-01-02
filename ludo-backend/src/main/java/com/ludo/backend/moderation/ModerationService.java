package com.ludo.backend.moderation;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ModerationService {
	public enum Category { OFFENSIVE_NAME, CHEATING, ABUSIVE_REACTIONS, OTHER }
	public enum ReportStatus { OPEN, REVIEWED, DISMISSED }
	public record CreateReportRequest(String targetAccountId, Category category, String details) {}
	public record Report(String id, String reporterAccountId, String reportedAccountId,
			String category, String details, String status) {}

	private final JdbcTemplate jdbc;

	public ModerationService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Transactional
	public void block(String blockerId, String blockedId) {
		if (blockerId.equals(blockedId)) {
			throw new IllegalArgumentException("An account cannot block itself");
		}
		if (!Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS(SELECT 1 FROM accounts WHERE id = ? AND deleted_at IS NULL)",
				Boolean.class, blockedId))) {
			throw new IllegalArgumentException("Player account was not found");
		}
		jdbc.update("INSERT INTO player_blocks (blocker_account_id, blocked_account_id) VALUES (?, ?) "
						+ "ON DUPLICATE KEY UPDATE created_at = created_at",
				blockerId, blockedId);
	}

	@Transactional
	public void unblock(String blockerId, String blockedId) {
		jdbc.update("DELETE FROM player_blocks WHERE blocker_account_id = ? AND blocked_account_id = ?",
				blockerId, blockedId);
	}

	@Transactional
	public String report(String reporterId, CreateReportRequest request) {
		if (request.targetAccountId() == null || request.targetAccountId().equals(reporterId)) {
			throw new IllegalArgumentException("A player must report another account");
		}
		if (request.category() == null) {
			throw new IllegalArgumentException("Report category is required");
		}
		if (request.details() != null && request.details().length() > 500) {
			throw new IllegalArgumentException("Report details must be at most 500 characters");
		}
		if (!Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS(SELECT 1 FROM accounts WHERE id = ? AND deleted_at IS NULL)",
				Boolean.class, request.targetAccountId()))) {
			throw new IllegalArgumentException("Reported account was not found");
		}
		String id = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO moderation_reports "
						+ "(id, reporter_account_id, reported_account_id, category, details, status) "
						+ "VALUES (?, ?, ?, ?, ?, 'OPEN')",
				id, reporterId, request.targetAccountId(), request.category().name(), request.details());
		return id;
	}

	@Transactional(readOnly = true)
	public List<Report> openReports() {
		return jdbc.query("SELECT id, reporter_account_id, reported_account_id, category, details, status "
						+ "FROM moderation_reports WHERE status = 'OPEN' ORDER BY created_at LIMIT 100",
				(result, row) -> new Report(result.getString("id"), result.getString("reporter_account_id"),
						result.getString("reported_account_id"), result.getString("category"),
						result.getString("details"), result.getString("status")));
	}

	@Transactional
	public void review(String adminId, String reportId, ReportStatus status) {
		if (status == null || status == ReportStatus.OPEN) {
			throw new IllegalArgumentException("Review status must be REVIEWED or DISMISSED");
		}
		int updated = jdbc.update("UPDATE moderation_reports SET status = ?, reviewed_at = CURRENT_TIMESTAMP(6), "
				+ "reviewer_account_id = ? WHERE id = ? AND status = 'OPEN'",
				status.name(), adminId, reportId);
		if (updated != 1) {
			throw new IllegalArgumentException("Open report was not found");
		}
		jdbc.update("INSERT INTO moderation_admin_audit "
						+ "(id, admin_account_id, action_code, target_report_id) VALUES (?, ?, ?, ?)",
				UUID.randomUUID().toString(), adminId, status.name(), reportId);
	}
}
