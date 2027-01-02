package com.ludo.backend.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class ProviderIdentityController {
	public record IdentityTokenRequest(
			@NotBlank String identityToken,
			String platform,
			String appleAuthorizationCode,
			String nonce) {}

	private final GuestAccountService guests;
	private final AccountUpgradeService upgrades;
	private final ProviderIdentityVerifier providerVerifier;

	public ProviderIdentityController(
			GuestAccountService guests,
			AccountUpgradeService upgrades,
			ProviderIdentityVerifier providerVerifier) {
		this.guests = guests;
		this.upgrades = upgrades;
		this.providerVerifier = providerVerifier;
	}

	@PostMapping("/google")
	public GuestDtos.SessionResponse google(@Valid @RequestBody IdentityTokenRequest request) {
		ProviderIdentityVerifier.VerifiedIdentity verified =
				providerVerifier.verifyGoogle(request.identityToken());
		return guests.createProviderSession(ProviderType.GOOGLE, verified.subject(), null, null);
	}

	@PostMapping("/apple")
	public GuestDtos.SessionResponse apple(@Valid @RequestBody IdentityTokenRequest request) {
		ProviderIdentityVerifier.VerifiedIdentity verified = verifyApple(request);
		return guests.createProviderSession(
				ProviderType.APPLE, verified.subject(), null, verified.appleRevocationTokenCiphertext());
	}

	@PostMapping("/upgrade/google")
	public ResponseEntity<?> upgradeGoogle(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody IdentityTokenRequest request) {
		ProviderIdentityVerifier.VerifiedIdentity verified =
				providerVerifier.verifyGoogle(request.identityToken());
		return upgradeResponse(upgrades.upgrade(
				jwt.getSubject(), jwt.getClaimAsString("session_id"), ProviderType.GOOGLE,
				verified.subject(), null));
	}

	@PostMapping("/upgrade/apple")
	public ResponseEntity<?> upgradeApple(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody IdentityTokenRequest request) {
		ProviderIdentityVerifier.VerifiedIdentity verified = verifyApple(request);
		return upgradeResponse(upgrades.upgrade(
				jwt.getSubject(), jwt.getClaimAsString("session_id"), ProviderType.APPLE,
				verified.subject(), verified.appleRevocationTokenCiphertext()));
	}

	@PostMapping("/account-switch/confirm/google")
	public ResponseEntity<?> confirmGoogleSwitch(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody AccountSwitchDtos.ConfirmationRequest request) {
		requireExplicitConfirmation(request.confirmed());
		ProviderIdentityVerifier.VerifiedIdentity verified =
				providerVerifier.verifyGoogle(request.identityToken());
		return completionResponse(upgrades.confirm(
				jwt.getSubject(), jwt.getClaimAsString("session_id"), request.confirmationToken(),
				ProviderType.GOOGLE, verified.subject(), null, true));
	}

	@PostMapping("/account-switch/confirm/apple")
	public ResponseEntity<?> confirmAppleSwitch(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody AccountSwitchDtos.ConfirmationRequest request) {
		requireExplicitConfirmation(request.confirmed());
		ProviderIdentityVerifier.VerifiedIdentity verified = providerVerifier.verifyApple(
				request.identityToken(), request.platform(), request.appleAuthorizationCode(), request.nonce());
		return completionResponse(upgrades.confirm(
				jwt.getSubject(), jwt.getClaimAsString("session_id"), request.confirmationToken(),
				ProviderType.APPLE, verified.subject(), verified.appleRevocationTokenCiphertext(), true));
	}

	@PostMapping("/account-switch/cancel")
	public ResponseEntity<Void> cancelSwitch(@AuthenticationPrincipal Jwt jwt) {
		upgrades.cancel(jwt.getSubject(), jwt.getClaimAsString("session_id"));
		return ResponseEntity.noContent().build();
	}

	private ProviderIdentityVerifier.VerifiedIdentity verifyApple(IdentityTokenRequest request) {
		return providerVerifier.verifyApple(
				request.identityToken(), request.platform(), request.appleAuthorizationCode(), request.nonce());
	}

	private void requireExplicitConfirmation(Boolean confirmed) {
		if (!Boolean.TRUE.equals(confirmed)) {
			throw new AccountLifecycleException(
					HttpStatus.CONFLICT, "SWITCH_CONFIRMATION_REQUIRED", "Explicit confirmation is required.");
		}
	}

	private ResponseEntity<?> upgradeResponse(AccountUpgradeService.UpgradeOutcome outcome) {
		if (outcome instanceof AccountUpgradeService.UpgradeResponse linked) {
			return ResponseEntity.ok(new AccountSwitchDtos.LinkedResponse(
					"LINKED", linked.accountId(), linked.profileId(), linked.displayName(), linked.provider().name()));
		}
		AccountUpgradeService.SwitchConfirmationRequired pending =
				(AccountUpgradeService.SwitchConfirmationRequired) outcome;
		return ResponseEntity.status(HttpStatus.CONFLICT).body(new AccountSwitchDtos.ConfirmationRequiredResponse(
				"PROVIDER_ACCOUNT_CONFLICT",
				pending.confirmationToken(),
				pending.expiresAt(),
				"That provider identity is linked to another account. Confirming switches accounts; guest progress will not carry over."));
	}

	private ResponseEntity<?> completionResponse(AccountUpgradeService.CompletionOutcome outcome) {
		if (outcome instanceof AccountUpgradeService.SwitchCompleted completed) {
			return ResponseEntity.ok(completed.session());
		}
		return ResponseEntity.status(HttpStatus.GONE).body(new AccountSwitchDtos.ErrorResponse(
				java.time.Instant.now(),
				HttpStatus.GONE.value(),
				"SWITCH_CONFIRMATION_EXPIRED",
				"The account switch confirmation expired. The guest account and session were retained."));
	}
}
