package com.ludo.backend.match;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import com.ludo.backend.realtime.RealtimeSocketHandler;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/matches")
public class MatchController {
	private final MatchService matches;
	private final RealtimeSocketHandler realtime;

	public MatchController(MatchService matches, RealtimeSocketHandler realtime) {
		this.matches = matches;
		this.realtime = realtime;
	}

	public record StartRequest(@NotBlank String roomId) {}

	@PostMapping
	public MatchDtos.MatchResponse start(@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody StartRequest request) {
		MatchDtos.MatchResponse response = matches.start(request.roomId(), jwt.getSubject());
		realtime.broadcastMatchSnapshot(request.roomId(), response);
		return response;
	}

	@PostMapping("/{matchId}/commands")
	public MatchDtos.MatchResponse command(@AuthenticationPrincipal Jwt jwt, @PathVariable String matchId,
			@Valid @RequestBody MatchDtos.CommandRequest request) {
		MatchDtos.MatchResponse response = matches.command(jwt.getSubject(), matchId, request);
		realtime.broadcastMatchSnapshot(matches.roomIdForMatch(matchId), response);
		return response;
	}
}
