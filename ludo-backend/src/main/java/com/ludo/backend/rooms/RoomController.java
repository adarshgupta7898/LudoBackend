package com.ludo.backend.rooms;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rooms")
public class RoomController {
	private final RoomService rooms;

	public RoomController(RoomService rooms) {
		this.rooms = rooms;
	}

	@PostMapping
	public RoomDtos.RoomResponse create(@AuthenticationPrincipal Jwt jwt) {
		return rooms.create(jwt.getSubject());
	}

	@PostMapping("/join")
	public RoomDtos.RoomResponse join(@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody RoomDtos.JoinRoomRequest request) {
		return rooms.join(jwt.getSubject(), request);
	}

	@DeleteMapping("/{roomId}")
	public void leave(@AuthenticationPrincipal Jwt jwt, @PathVariable String roomId) {
		rooms.leave(jwt.getSubject(), roomId);
	}

	@PostMapping("/{roomId}/ready")
	public void ready(@AuthenticationPrincipal Jwt jwt, @PathVariable String roomId,
			@Valid @RequestBody RoomDtos.ReadyRequest request) {
		rooms.setReady(jwt.getSubject(), roomId, request.ready());
	}
}
