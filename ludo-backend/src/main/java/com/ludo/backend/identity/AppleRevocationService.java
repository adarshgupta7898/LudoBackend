package com.ludo.backend.identity;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.stereotype.Service;

@Service
public class AppleRevocationService {
	private final SecretCipher secretCipher;
	private final AppleOAuthClient apple;

	public AppleRevocationService(SecretCipher secretCipher, AppleOAuthClient apple) {
		this.secretCipher = secretCipher;
		this.apple = apple;
	}

	public Attempt revoke(byte[] encryptedToken) {
		if (encryptedToken == null || encryptedToken.length == 0) {
			return new Attempt("NO_TOKEN", null);
		}
		if (!apple.isConfigured()) {
			return new Attempt("UNAVAILABLE", "APPLE_REVOCATION_NOT_CONFIGURED");
		}
		byte[] plaintext;
		try {
			plaintext = secretCipher.decrypt(encryptedToken);
		} catch (IllegalStateException | IllegalArgumentException exception) {
			return new Attempt("FAILED", "TOKEN_DECRYPTION_FAILED");
		}
		try {
			String refreshToken = new String(plaintext, StandardCharsets.UTF_8);
			apple.revokeRefreshToken(refreshToken);
			return new Attempt("SUCCEEDED", null);
		} catch (AppleOAuthClient.AppleOAuthException exception) {
			return new Attempt("FAILED", "APPLE_REVOCATION_FAILED");
		} finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}

	public record Attempt(String status, String failureCode) {}
}
