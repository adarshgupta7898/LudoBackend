package com.ludo.backend.identity;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SecretCipher {
	private static final int NONCE_BYTES = 12;
	private static final int TAG_BITS = 128;
	private final SecretKeySpec key;
	private final SecureRandom random = new SecureRandom();

	public SecretCipher(@Value("${SESSION_ENCRYPTION_KEY}") String encodedKey) {
		byte[] decoded;
		try {
			decoded = Base64.getDecoder().decode(encodedKey);
		} catch (IllegalArgumentException exception) {
			throw new IllegalStateException("SESSION_ENCRYPTION_KEY must be valid Base64", exception);
		}
		if (decoded.length != 32) {
			throw new IllegalStateException("SESSION_ENCRYPTION_KEY must decode to 32 bytes");
		}
		this.key = new SecretKeySpec(decoded, "AES");
		Arrays.fill(decoded, (byte) 0);
	}

	public byte[] encrypt(byte[] plaintext) {
		try {
			byte[] nonce = new byte[NONCE_BYTES];
			random.nextBytes(nonce);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
			byte[] encrypted = cipher.doFinal(plaintext);
			byte[] result = Arrays.copyOf(nonce, nonce.length + encrypted.length);
			System.arraycopy(encrypted, 0, result, nonce.length, encrypted.length);
			return result;
		} catch (Exception exception) {
			throw new IllegalStateException("Could not encrypt session data", exception);
		}
	}

	public byte[] decrypt(byte[] ciphertext) {
		if (ciphertext == null || ciphertext.length <= NONCE_BYTES) {
			throw new IllegalArgumentException("Invalid encrypted session data");
		}
		try {
			byte[] nonce = Arrays.copyOfRange(ciphertext, 0, NONCE_BYTES);
			byte[] encrypted = Arrays.copyOfRange(ciphertext, NONCE_BYTES, ciphertext.length);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
			return cipher.doFinal(encrypted);
		} catch (Exception exception) {
			throw new IllegalStateException("Could not decrypt session data", exception);
		}
	}
}
