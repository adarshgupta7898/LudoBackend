package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;

class ProviderIdentityVerifierTest {
	private static final String ISSUER = "https://provider.test";
	private static final String AUDIENCE = "mobile-client";
	private KeyPair keyPair;
	private HttpServer jwksServer;
	private String jwksUri;

	@BeforeEach
	void startLocalJwks() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		keyPair = generator.generateKeyPair();
		RSAKey publicJwk = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
				.keyID("test-signing-key")
				.algorithm(JWSAlgorithm.RS256)
				.build();
		byte[] jwks = ("{\"keys\":[" + publicJwk.toPublicJWK().toJSONString() + "]}")
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		jwksServer.createContext("/keys", exchange -> {
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, jwks.length);
			try (var output = exchange.getResponseBody()) {
				output.write(jwks);
			}
		});
		jwksServer.start();
		jwksUri = "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/keys";
	}

	@AfterEach
	void stopLocalJwks() {
		if (jwksServer != null) {
			jwksServer.stop(0);
		}
	}

	@Test
	void verifiesSignatureIssuerAudienceAndExpiry() throws Exception {
		JwtDecoder decoder = ProviderIdentityVerifier.providerDecoder(jwksUri, ISSUER, AUDIENCE);

		assertEquals("provider-subject", decoder.decode(token(ISSUER, AUDIENCE, Instant.now().plusSeconds(120)))
				.getSubject());
		assertThrows(JwtException.class,
				() -> decoder.decode(token(ISSUER, "different-client", Instant.now().plusSeconds(120))));
		assertThrows(JwtException.class,
				() -> decoder.decode(token("https://untrusted.test", AUDIENCE, Instant.now().plusSeconds(120))));
		assertThrows(JwtException.class,
				() -> decoder.decode(token(ISSUER, AUDIENCE, Instant.now().minusSeconds(10))));
	}

	private String token(String issuer, String audience, Instant expiresAt) throws Exception {
		Instant now = Instant.now();
		SignedJWT signed = new SignedJWT(
				new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-signing-key").build(),
				new JWTClaimsSet.Builder()
						.issuer(issuer)
						.subject("provider-subject")
						.audience(audience)
						.issueTime(Date.from(now))
						.expirationTime(Date.from(expiresAt))
						.build());
		signed.sign(new RSASSASigner(keyPair.getPrivate()));
		return signed.serialize();
	}
}
