package com.ludo.backend.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.beans.factory.annotation.Autowired;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class AppleOAuthClient {
	private static final String APPLE_ISSUER = "https://appleid.apple.com";
	private static final URI TOKEN_ENDPOINT = URI.create(APPLE_ISSUER + "/auth/token");
	private static final URI REVOCATION_ENDPOINT = URI.create(APPLE_ISSUER + "/auth/revoke");

	private final String clientId;
	private final String teamId;
	private final String keyId;
	private final String privateKeyBase64;
	private final HttpClient httpClient;
	private final ObjectMapper objectMapper;
	private final Clock clock;
	private final URI tokenEndpoint;
	private final URI revocationEndpoint;

	@Autowired
	public AppleOAuthClient(
			@Value("${APPLE_CLIENT_ID:}") String clientId,
			@Value("${APPLE_TEAM_ID:}") String teamId,
			@Value("${APPLE_KEY_ID:}") String keyId,
			@Value("${APPLE_PRIVATE_KEY_BASE64:}") String privateKeyBase64,
			ObjectMapper objectMapper) {
		this(clientId, teamId, keyId, privateKeyBase64, objectMapper, Clock.systemUTC(),
				TOKEN_ENDPOINT, REVOCATION_ENDPOINT);
	}

	AppleOAuthClient(String clientId, String teamId, String keyId, String privateKeyBase64,
			ObjectMapper objectMapper, Clock clock, URI tokenEndpoint, URI revocationEndpoint) {
		this.clientId = clientId;
		this.teamId = teamId;
		this.keyId = keyId;
		this.privateKeyBase64 = privateKeyBase64;
		this.objectMapper = objectMapper;
		this.clock = clock;
		this.tokenEndpoint = tokenEndpoint;
		this.revocationEndpoint = revocationEndpoint;
		this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	}

	public AppleTokens exchangeAuthorizationCode(String authorizationCode) {
		JsonNode response = postForm(tokenEndpoint, "grant_type", "authorization_code",
				"code", authorizationCode);
		JsonNode identityToken = response.get("id_token");
		if (identityToken == null || !identityToken.isTextual() || identityToken.asText().isBlank()) {
			throw new AppleOAuthException("Apple did not return an identity token");
		}
		JsonNode refreshToken = response.get("refresh_token");
		return new AppleTokens(identityToken.asText(),
				refreshToken != null && refreshToken.isTextual() && !refreshToken.asText().isBlank()
						? refreshToken.asText() : null);
	}

	public void revokeRefreshToken(String refreshToken) {
		postForm(revocationEndpoint, "token", refreshToken,
				"token_type_hint", "refresh_token");
	}

	public boolean isConfigured() {
		return clientId != null && !clientId.isBlank()
				&& teamId != null && !teamId.isBlank()
				&& keyId != null && !keyId.isBlank()
				&& privateKeyBase64 != null && !privateKeyBase64.isBlank();
	}

	private JsonNode postForm(URI endpoint, String... parameters) {
		try {
			StringBuilder form = new StringBuilder();
			append(form, "client_id", clientId);
			append(form, "client_secret", clientSecret());
			for (int index = 0; index < parameters.length; index += 2) {
				append(form, parameters[index], parameters[index + 1]);
			}
			HttpRequest request = HttpRequest.newBuilder(endpoint)
					.timeout(Duration.ofSeconds(10))
					.header("Content-Type", "application/x-www-form-urlencoded")
					.POST(HttpRequest.BodyPublishers.ofString(form.toString()))
					.build();
			HttpResponse<String> response = httpClient.send(request,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				throw new AppleOAuthException("Apple OAuth request failed");
			}
			if (response.body().isBlank()) {
				return objectMapper.createObjectNode();
			}
			return objectMapper.readTree(response.body());
		} catch (AppleOAuthException exception) {
			throw exception;
		} catch (Exception exception) {
			throw new AppleOAuthException("Apple OAuth request failed");
		}
	}

	private String clientSecret() {
		if (!isConfigured()) {
			throw new AppleOAuthException("Apple OAuth is not fully configured");
		}
		try {
			byte[] encodedKey = Base64.getDecoder().decode(privateKeyBase64);
			ECPrivateKey privateKey;
			try {
				privateKey = (ECPrivateKey) KeyFactory.getInstance("EC")
						.generatePrivate(new PKCS8EncodedKeySpec(encodedKey));
			} finally {
				java.util.Arrays.fill(encodedKey, (byte) 0);
			}
			if (privateKey.getParams().getCurve().getField().getFieldSize() != 256) {
				throw new AppleOAuthException("Apple signing key must use the P-256 curve");
			}
			Instant now = Instant.now(clock);
			JWTClaimsSet claims = new JWTClaimsSet.Builder()
					.issuer(teamId)
					.subject(clientId)
					.audience(APPLE_ISSUER)
					.issueTime(Date.from(now))
					.expirationTime(Date.from(now.plusSeconds(300)))
					.build();
			SignedJWT jwt = new SignedJWT(
					new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(keyId).type(JOSEObjectType.JWT).build(),
					claims);
			JWSSigner signer = new ECDSASigner(privateKey);
			jwt.sign(signer);
			return jwt.serialize();
		} catch (Exception exception) {
			throw new AppleOAuthException("Apple OAuth signing configuration is invalid");
		}
	}

	private void append(StringBuilder form, String name, String value) {
		if (!form.isEmpty()) {
			form.append('&');
		}
		form.append(URLEncoder.encode(name, StandardCharsets.UTF_8))
				.append('=')
				.append(URLEncoder.encode(value, StandardCharsets.UTF_8));
	}

	public record AppleTokens(String identityToken, String refreshToken) {}

	public static final class AppleOAuthException extends RuntimeException {
		public AppleOAuthException(String message) {
			super(message);
		}
	}
}
