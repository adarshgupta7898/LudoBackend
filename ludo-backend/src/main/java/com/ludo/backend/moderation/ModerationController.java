package com.ludo.backend.moderation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ModerationController {
	public record CreateReportRequest(@NotBlank String targetAccountId,
			@NotNull ModerationService.Category category, @Size(max = 500) String details) {}
	public record ReviewRequest(@NotNull ModerationService.ReportStatus status) {}

	private final ModerationService moderation;

	public ModerationController(ModerationService moderation) {
		this.moderation = moderation;
	}

	@PostMapping("/players/{accountId}/block")
	public void block(@AuthenticationPrincipal Jwt jwt, @PathVariable String accountId) {
		moderation.block(jwt.getSubject(), accountId);
	}

	@DeleteMapping("/players/{accountId}/block")
	public void unblock(@AuthenticationPrincipal Jwt jwt, @PathVariable String accountId) {
		moderation.unblock(jwt.getSubject(), accountId);
	}

	@PostMapping("/moderation/reports")
	public String report(@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody CreateReportRequest request) {
		return moderation.report(jwt.getSubject(), new ModerationService.CreateReportRequest(
				request.targetAccountId(), request.category(), request.details()));
	}

	@GetMapping("/moderation/admin/reports")
	public List<ModerationService.Report> reports() {
		return moderation.openReports();
	}

	@PatchMapping("/moderation/admin/reports/{reportId}")
	public void review(@AuthenticationPrincipal Jwt jwt, @PathVariable String reportId,
			@Valid @RequestBody ReviewRequest request) {
		moderation.review(jwt.getSubject(), reportId, request.status());
	}
}
