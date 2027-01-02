package com.ludo.backend.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/account-deletion")
public class AccountDeletionController {
	public record VerificationCodeRequest(
			@NotBlank @Size(min = 32, max = 128) String code) {}

	private final AccountDeletionService deletions;

	public AccountDeletionController(AccountDeletionService deletions) {
		this.deletions = deletions;
	}

	@PostMapping("/verification-code")
	@ResponseStatus(HttpStatus.CREATED)
	public void registerVerificationCode(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody VerificationCodeRequest request) {
		deletions.registerGuestVerificationCode(jwt.getSubject(), request.code());
	}

	@DeleteMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteAuthenticatedAccount(@AuthenticationPrincipal Jwt jwt) {
		deletions.deleteAuthenticatedAccount(jwt.getSubject());
	}
}
