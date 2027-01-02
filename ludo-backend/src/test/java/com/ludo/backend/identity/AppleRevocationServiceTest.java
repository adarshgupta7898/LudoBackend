package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class AppleRevocationServiceTest {
	private final SecretCipher cipher =
			new SecretCipher(Base64.getEncoder().encodeToString(new byte[32]));

	@Test
	void decryptsStoredRefreshTokenOnlyForConfiguredAppleRevocation() {
		AppleOAuthClient apple = mock(AppleOAuthClient.class);
		when(apple.isConfigured()).thenReturn(true);
		byte[] encryptedToken = cipher.encrypt("apple-refresh-token".getBytes(StandardCharsets.UTF_8));

		AppleRevocationService.Attempt attempt =
				new AppleRevocationService(cipher, apple).revoke(encryptedToken);

		assertEquals("SUCCEEDED", attempt.status());
		verify(apple).revokeRefreshToken("apple-refresh-token");
	}

	@Test
	void recordsMissingConfigurationAndRevocationFailureWithoutReturningCredentials() {
		AppleOAuthClient unavailableApple = mock(AppleOAuthClient.class);
		when(unavailableApple.isConfigured()).thenReturn(false);
		AppleRevocationService.Attempt unavailable =
				new AppleRevocationService(cipher, unavailableApple).revoke(new byte[] { 1, 2, 3 });
		assertEquals("UNAVAILABLE", unavailable.status());

		AppleOAuthClient failingApple = mock(AppleOAuthClient.class);
		when(failingApple.isConfigured()).thenReturn(true);
		doThrow(new AppleOAuthClient.AppleOAuthException("failure"))
				.when(failingApple).revokeRefreshToken("apple-refresh-token");
		AppleRevocationService.Attempt failed = new AppleRevocationService(cipher, failingApple)
				.revoke(cipher.encrypt("apple-refresh-token".getBytes(StandardCharsets.UTF_8)));

		assertEquals("FAILED", failed.status());
		assertEquals("APPLE_REVOCATION_FAILED", failed.failureCode());
	}

	@Test
	void recordsAbsenceOfAnAppleToken() {
		AppleOAuthClient apple = mock(AppleOAuthClient.class);

		AppleRevocationService.Attempt attempt = new AppleRevocationService(cipher, apple).revoke(null);

		assertEquals("NO_TOKEN", attempt.status());
	}
}
