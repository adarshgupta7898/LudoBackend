package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AppleOAuthClientTest {
	@Test
	void exchangesCodeAndSignsShortLivedAppleClientSecretForExchangeAndRevocation() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
		generator.initialize(new ECGenParameterSpec("secp256r1"));
		KeyPair signingKey = generator.generateKeyPair();
		AtomicReference<String> tokenRequest = new AtomicReference<>();
		AtomicReference<String> revokeRequest = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/auth/token", exchange -> {
			tokenRequest.set(readBody(exchange));
			write(exchange, 200, "{\"id_token\":\"signed-identity\",\"refresh_token\":\"revocable-token\"}");
		});
		server.createContext("/auth/revoke", exchange -> {
			revokeRequest.set(readBody(exchange));
			write(exchange, 200, "");
		});
		server.start();
		try {
			URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
			String encodedPrivateKey = java.util.Base64.getEncoder()
					.encodeToString(signingKey.getPrivate().getEncoded());
			AppleOAuthClient client = new AppleOAuthClient("client-id", "team-id", "key-id",
					encodedPrivateKey, new ObjectMapper(), Clock.systemUTC(),
					base.resolve("/auth/token"), base.resolve("/auth/revoke"));

			AppleOAuthClient.AppleTokens tokens = client.exchangeAuthorizationCode("one-time-code");
			assertEquals("signed-identity", tokens.identityToken());
			assertEquals("revocable-token", tokens.refreshToken());
			assertSignedClientSecret(form(tokenRequest.get()).get("client_secret"),
					(ECPublicKey) signingKey.getPublic());

			client.revokeRefreshToken(tokens.refreshToken());
			Map<String, String> revokeFields = form(revokeRequest.get());
			assertEquals("revocable-token", revokeFields.get("token"));
			assertEquals("refresh_token", revokeFields.get("token_type_hint"));
			assertSignedClientSecret(revokeFields.get("client_secret"),
					(ECPublicKey) signingKey.getPublic());
		} finally {
			server.stop(0);
		}
	}

	@Test
	void missingAppleCredentialsFailClosed() {
		AppleOAuthClient client = new AppleOAuthClient("", "", "", "",
				new ObjectMapper(), Clock.systemUTC(), URI.create("https://invalid.example/token"),
				URI.create("https://invalid.example/revoke"));

		assertTrue(!client.isConfigured());
	}

	private void assertSignedClientSecret(String serialized, ECPublicKey publicKey) throws Exception {
		assertNotNull(serialized);
		SignedJWT signed = SignedJWT.parse(serialized);
		assertEquals(JWSAlgorithm.ES256, signed.getHeader().getAlgorithm());
		assertTrue(signed.verify(new ECDSAVerifier(publicKey)));
		assertEquals("team-id", signed.getJWTClaimsSet().getIssuer());
		assertEquals("client-id", signed.getJWTClaimsSet().getSubject());
		assertEquals("https://appleid.apple.com", signed.getJWTClaimsSet().getAudience().getFirst());
		assertTrue(signed.getJWTClaimsSet().getExpirationTime().getTime()
				- signed.getJWTClaimsSet().getIssueTime().getTime() <= 300_000);
	}

	private Map<String, String> form(String encoded) {
		return Arrays.stream(encoded.split("&"))
				.map(part -> part.split("=", 2))
				.collect(java.util.stream.Collectors.toMap(
						pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
						pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
	}

	private String readBody(HttpExchange exchange) throws IOException {
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		exchange.getRequestBody().close();
		return body;
	}

	private void write(HttpExchange exchange, int status, String body) throws IOException {
		byte[] response = body.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, response.length);
		exchange.getResponseBody().write(response);
		exchange.close();
	}
}
