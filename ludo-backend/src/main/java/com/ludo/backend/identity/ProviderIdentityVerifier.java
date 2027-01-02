package com.ludo.backend.identity;

import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class ProviderIdentityVerifier {
	private final String googleAudience;
	private final String appleAudience;
	private final JwtDecoder googleDecoder;
	private final JwtDecoder appleDecoder;
	private final AppleOAuthClient appleOAuth;
	private final SecretCipher secretCipher;

	public ProviderIdentityVerifier(
			AppleOAuthClient appleOAuth,
			SecretCipher secretCipher,
			@Value("${GOOGLE_CLIENT_ID:}") String googleAudience,
			@Value("${APPLE_CLIENT_ID:}") String appleAudience) {
		this.appleOAuth = appleOAuth;
		this.secretCipher = secretCipher;
		this.googleAudience = googleAudience;
		this.appleAudience = appleAudience;
		this.googleDecoder = providerDecoder(
				"https://www.googleapis.com/oauth2/v3/certs", "https://accounts.google.com", googleAudience);
		this.appleDecoder = providerDecoder(
				"https://appleid.apple.com/auth/keys", "https://appleid.apple.com", appleAudience);
	}

	public VerifiedIdentity verifyGoogle(String identityToken) {
		if (googleAudience.isBlank()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Google sign-in is not configured");
		}
		Jwt token = verify(identityToken, googleDecoder);
		return new VerifiedIdentity(requireSubject(token), null);
	}

	public VerifiedIdentity verifyApple(String identityToken, String platform, String authorizationCode, String nonce) {
		if (!"ios".equalsIgnoreCase(platform)) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Apple sign-in is available only on iOS");
		}
		if (appleAudience.isBlank() || !appleOAuth.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Apple sign-in is not configured");
		}
		if (authorizationCode == null || authorizationCode.isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Apple authorization code is required");
		}
		Jwt submittedIdentity = verify(identityToken, appleDecoder);
		verifyNonce(nonce, submittedIdentity);
		String submittedSubject = requireSubject(submittedIdentity);
		AppleOAuthClient.AppleTokens tokens;
		try {
			tokens = appleOAuth.exchangeAuthorizationCode(authorizationCode);
		} catch (AppleOAuthClient.AppleOAuthException exception) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Apple authorization failed");
		}
		Jwt exchangedIdentity = verify(tokens.identityToken(), appleDecoder);
		if (!submittedSubject.equals(requireSubject(exchangedIdentity))) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Apple authorization failed");
		}
		verifyNonce(nonce, exchangedIdentity);
		byte[] encryptedRefreshToken = tokens.refreshToken() == null
				? null : secretCipher.encrypt(tokens.refreshToken().getBytes(StandardCharsets.UTF_8));
		return new VerifiedIdentity(submittedSubject, encryptedRefreshToken);
	}

	static JwtDecoder providerDecoder(String jwksUri, String issuer, String audience) {
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwksUri).build();
		OAuth2TokenValidator<Jwt> audienceValidator = jwt ->
				audience != null && !audience.isBlank() && jwt.getAudience().contains(audience)
						? OAuth2TokenValidatorResult.success()
						: OAuth2TokenValidatorResult.failure(
								new OAuth2Error("invalid_token", "Required provider audience is missing", null));
		decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
				JwtValidators.createDefaultWithIssuer(issuer), audienceValidator));
		return decoder;
	}

	private Jwt verify(String identityToken, JwtDecoder decoder) {
		try {
			return decoder.decode(identityToken);
		} catch (Exception exception) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Identity token verification failed");
		}
	}

	private void verifyNonce(String requestedNonce, Jwt token) {
		if (requestedNonce != null && !requestedNonce.isBlank()
				&& !requestedNonce.equals(token.getClaimAsString("nonce"))) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Identity token verification failed");
		}
	}

	private String requireSubject(Jwt token) {
		String subject = token.getSubject();
		if (subject == null || subject.isBlank()) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Identity token verification failed");
		}
		return subject;
	}

	public record VerifiedIdentity(String subject, byte[] appleRevocationTokenCiphertext) {}
}
