package com.ludo.backend.rooms;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class RoomDtos {
	private RoomDtos() {}
	public record CreateRoomRequest() {}
	public record JoinRoomRequest(
			@NotBlank @Size(min = 6, max = 6) @Pattern(regexp = "[A-Z0-9]+") String code,
			@NotBlank @Size(min = 32) String invitationToken) {}
	public record RoomResponse(String roomId, String code, String status, Instant expiresAt, String invitationToken) {}
	public record ReadyRequest(@NotNull Boolean ready) {}
}
