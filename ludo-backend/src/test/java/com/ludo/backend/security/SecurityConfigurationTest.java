package com.ludo.backend.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import com.ludo.backend.identity.ProviderIdentityController;
import com.ludo.backend.rooms.RoomDtos;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

class SecurityConfigurationTest {
	private static final String SECRET = "a-test-only-signing-secret-with-32-bytes-minimum";

	@Test
	void acceptsOnlyExpectedIssuerAudienceAndUnexpiredJwt() throws Exception {
		JdbcTemplate jdbc = mock(JdbcTemplate.class);
		when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(), any())).thenReturn(Boolean.TRUE);
		JwtDecoder decoder = new SecurityConfiguration().jwtDecoder(
				SECRET, "https://issuer.example", "ludo-mobile", jdbc);

		var decoded = decoder.decode(token("https://issuer.example", "ludo-mobile",
				Instant.now().plusSeconds(120)));

		assertEquals("account-id", decoded.getSubject());
		assertThrows(JwtException.class, () -> decoder.decode(token(
				"https://wrong.example", "ludo-mobile", Instant.now().plusSeconds(120))));
		assertThrows(JwtException.class, () -> decoder.decode(token(
				"https://issuer.example", "other-client", Instant.now().plusSeconds(120))));
		assertThrows(JwtException.class, () -> decoder.decode(token(
				"https://issuer.example", "ludo-mobile", Instant.now().minusSeconds(1))));
	}

	@Test
	void rejectsSigningKeysShorterThan256Bits() {
		assertThrows(IllegalStateException.class, () -> new SecurityConfiguration().jwtDecoder(
				"short-key", "https://issuer.example", "ludo-mobile", mock(JdbcTemplate.class)));
	}

	@Test
	void rejectsRevokedOrMissingSessions() throws Exception {
		JdbcTemplate jdbc = mock(JdbcTemplate.class);
		when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(), any())).thenReturn(Boolean.FALSE);
		JwtDecoder decoder = new SecurityConfiguration().jwtDecoder(
				SECRET, "https://issuer.example", "ludo-mobile", jdbc);

		assertThrows(JwtException.class, () -> decoder.decode(token(
				"https://issuer.example", "ludo-mobile", Instant.now().plusSeconds(120))));
	}

	@Test
	void rejectsWildcardCorsOrigins() {
		assertThrows(IllegalStateException.class,
				() -> new SecurityConfiguration().corsConfigurationSource("*"));
	}

	@Test
	void providerAndReadyRequestDtosRejectMissingRequiredFields() {
		Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

		assertEquals(1, validator.validate(
				new ProviderIdentityController.IdentityTokenRequest("", null, null, null)).size());
		assertEquals(1, validator.validate(new RoomDtos.ReadyRequest(null)).size());
		assertEquals(0, validator.validate(new RoomDtos.ReadyRequest(true)).size());
	}

	private String token(String issuer, String audience, Instant expiresAt) throws Exception {
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.issuer(issuer)
				.subject("account-id")
				.claim("session_id", "session-id")
				.audience(audience)
				.issueTime(Date.from(Instant.now()))
				.expirationTime(Date.from(expiresAt))
				.build();
		SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
		signed.sign(new MACSigner(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		return signed.serialize();
	}
}
