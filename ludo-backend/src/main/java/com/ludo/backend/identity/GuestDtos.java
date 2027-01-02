package com.ludo.backend.identity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;

public final class GuestDtos {
	private GuestDtos() {}

	public record GuestCreateRequest(
			@NotBlank @Size(max = 128) String deviceId,
			@Size(max = 20) String displayName) {}

	public record RefreshRequest(
			@NotBlank String refreshToken,
			@NotBlank @Pattern(regexp = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}") String requestId) {}

	public record RevokeRequest(@NotBlank String sessionId) {}

	public record SessionResponse(
			String accountId,
			String profileId,
			String displayName,
			String sessionId,
			String accessToken,
			String refreshToken,
			long expiresInSeconds,
			String warning) {}
}
