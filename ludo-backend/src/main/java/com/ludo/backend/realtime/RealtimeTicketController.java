package com.ludo.backend.realtime;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/realtime/tickets")
public class RealtimeTicketController {
	private final RealtimeTicketService tickets;

	public RealtimeTicketController(RealtimeTicketService tickets) {
		this.tickets = tickets;
	}

	@PostMapping
	public RealtimeTicketService.TicketResponse issue(
			@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TicketRequest request) {
		return tickets.issue(jwt.getSubject(), jwt.getClaimAsString("session_id"), request.roomId());
	}

	public record TicketRequest(@NotBlank String roomId) {}
}
