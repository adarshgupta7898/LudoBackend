package com.ludo.backend.identity;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
	private final GuestAccountService guests;

	public AuthController(GuestAccountService guests) {
		this.guests = guests;
	}

	@PostMapping("/guest")
	@ResponseStatus(HttpStatus.CREATED)
	public GuestDtos.SessionResponse guest(@Valid @RequestBody GuestDtos.GuestCreateRequest request) {
		return guests.createOrResume(request);
	}

	@PostMapping("/refresh")
	public GuestDtos.SessionResponse refresh(@Valid @RequestBody GuestDtos.RefreshRequest request) {
		return guests.refresh(request);
	}

	@PostMapping("/sessions/revoke")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void revoke(@Valid @RequestBody GuestDtos.RevokeRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		guests.revoke(jwt.getSubject(), request.sessionId());
	}
}
