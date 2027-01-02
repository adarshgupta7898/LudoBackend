package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class SecretCipherTest {
	private final SecretCipher cipher = new SecretCipher(
			Base64.getEncoder().encodeToString(new byte[32]));

	@Test
	void encryptsAndDecryptsDataWithoutStoringPlaintext() {
		byte[] plaintext = "rotation-response".getBytes(java.nio.charset.StandardCharsets.UTF_8);

		byte[] encrypted = cipher.encrypt(plaintext);

		assertArrayEquals(plaintext, cipher.decrypt(encrypted));
		org.junit.jupiter.api.Assertions.assertFalse(
				java.util.Arrays.equals(plaintext, encrypted));
	}

	@Test
	void rejectsModifiedCiphertext() {
		byte[] encrypted = cipher.encrypt(new byte[] { 1, 2, 3 });
		encrypted[encrypted.length - 1] ^= 1;

		assertThrows(IllegalStateException.class, () -> cipher.decrypt(encrypted));
	}

	@Test
	void requiresExactly32BytesOfKeyMaterial() {
		assertThrows(IllegalStateException.class, () -> new SecretCipher(
				Base64.getEncoder().encodeToString(new byte[16])));
	}
}
