package com.ludo.backend.identity;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
	private final byte[] secret;
	private final String issuer;
	private final String audience;

	public JwtService(
			@Value("${JWT_SECRET}") String secret,
			@Value("${ludo.security.jwt.issuer}") String issuer,
			@Value("${ludo.security.jwt.audience}") String audience) {
		this.secret = secret.getBytes(StandardCharsets.UTF_8);
		if (this.secret.length < 32) {
			throw new IllegalStateException("JWT_SECRET must contain at least 32 UTF-8 bytes");
		}
		this.issuer = issuer;
		this.audience = audience;
	}

	public String createAccessToken(String accountId, String sessionId, int expiresInSeconds) {
		try {
			Instant now = Instant.now();
			JWTClaimsSet claims = new JWTClaimsSet.Builder()
					.issuer(issuer)
					.subject(accountId)
					.claim("session_id", sessionId)
					.audience(audience)
					.issueTime(Date.from(now))
					.expirationTime(Date.from(now.plusSeconds(expiresInSeconds)))
					.build();
			SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
			jwt.sign(new MACSigner(secret));
			return jwt.serialize();
		} catch (JOSEException exception) {
			throw new IllegalStateException("Could not create access token", exception);
		}
	}
}
