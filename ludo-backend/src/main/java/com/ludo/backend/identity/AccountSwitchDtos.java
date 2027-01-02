package com.ludo.backend.identity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public final class AccountSwitchDtos {
	private AccountSwitchDtos() {}

	public record ConfirmationRequest(
			@NotBlank String confirmationToken,
			@NotBlank String identityToken,
			String platform,
			String appleAuthorizationCode,
			String nonce,
			@NotNull Boolean confirmed) {}

	public record ConfirmationRequiredResponse(
			String code,
			String confirmationToken,
			java.time.Instant expiresAt,
			String warning) {}

	public record LinkedResponse(
			String status,
			String accountId,
			String profileId,
			String displayName,
			String provider) {}

	public record ErrorResponse(
			java.time.Instant timestamp,
			int status,
			String code,
			String message) {}
}
