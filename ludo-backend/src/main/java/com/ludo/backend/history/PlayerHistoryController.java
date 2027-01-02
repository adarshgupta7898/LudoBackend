package com.ludo.backend.history;

import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class PlayerHistoryController {
	private final PlayerHistoryService history;

	public PlayerHistoryController(PlayerHistoryService history) {
		this.history = history;
	}

	@GetMapping("/history")
	public List<PlayerHistoryService.MatchHistory> history(@AuthenticationPrincipal Jwt jwt) {
		return history.history(jwt.getSubject());
	}

	@GetMapping("/statistics")
	public PlayerHistoryService.Statistics statistics(@AuthenticationPrincipal Jwt jwt) {
		return history.statistics(jwt.getSubject());
	}
}
