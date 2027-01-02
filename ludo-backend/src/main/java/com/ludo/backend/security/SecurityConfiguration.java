package com.ludo.backend.security;

import jakarta.servlet.DispatcherType;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collection;
import java.nio.charset.StandardCharsets;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class SecurityConfiguration {
	private static final String ACTIVE_SESSION_QUERY = "SELECT EXISTS(SELECT 1 FROM auth_sessions s "
			+ "JOIN accounts a ON a.id = s.account_id WHERE s.id = ? AND s.account_id = ? "
			+ "AND s.revoked_at IS NULL AND a.deleted_at IS NULL)";
	private static final String ACTIVE_ADMIN_ROLE_QUERY = "SELECT EXISTS(SELECT 1 FROM account_roles "
			+ "WHERE account_id = ? AND role_code = 'ADMIN' AND revoked_at IS NULL)";

	@Bean
	JwtDecoder jwtDecoder(
			@Value("${JWT_SECRET}") String secret,
			@Value("${ludo.security.jwt.issuer}") String issuer,
			@Value("${ludo.security.jwt.audience}") String audience,
			JdbcTemplate jdbc) {
		if (secret.getBytes(StandardCharsets.UTF_8).length < 32) {
			throw new IllegalStateException("JWT_SECRET must contain at least 32 UTF-8 bytes");
		}
		SecretKeySpec key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key)
				.macAlgorithm(MacAlgorithm.HS256)
				.build();
		OAuth2TokenValidator<Jwt> audienceValidator = jwt -> jwt.getAudience().contains(audience)
				? OAuth2TokenValidatorResult.success()
				: OAuth2TokenValidatorResult.failure(
						new OAuth2Error("invalid_token", "Required JWT audience is missing", null));
		OAuth2TokenValidator<Jwt> sessionValidator = jwt -> {
			String sessionId = jwt.getClaimAsString("session_id");
			String accountId = jwt.getSubject();
			if (sessionId == null || sessionId.isBlank() || accountId == null || accountId.isBlank()) {
				return OAuth2TokenValidatorResult.failure(
						new OAuth2Error("invalid_token", "Authentication session is invalid", null));
			}
			Boolean active = jdbc.queryForObject(
					ACTIVE_SESSION_QUERY, Boolean.class, sessionId, accountId);
			return Boolean.TRUE.equals(active)
					? OAuth2TokenValidatorResult.success()
					: OAuth2TokenValidatorResult.failure(
							new OAuth2Error("invalid_token", "Authentication session is no longer active", null));
		};
		decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
				JwtValidators.createDefaultWithIssuer(issuer), audienceValidator, sessionValidator));
		return decoder;
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder, JdbcTemplate jdbc)
			throws Exception {
		return http
				.csrf(AbstractHttpConfigurer::disable)
				.cors(cors -> {})
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt
						.decoder(jwtDecoder)
						.jwtAuthenticationConverter(jwtAuthenticationConverter(jdbc))))
				.authorizeHttpRequests(authorize -> authorize
						.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
						.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
						.requestMatchers(
								"/api/v1/auth/guest",
								"/api/v1/auth/refresh",
								"/api/v1/auth/google",
								"/api/v1/auth/apple").permitAll()
						.requestMatchers("/ws/v1").permitAll()
						.requestMatchers(HttpMethod.GET, "/api/v1/web/**").permitAll()
						.requestMatchers(HttpMethod.POST, "/api/v1/web/account-deletion").permitAll()
						.requestMatchers("/api/v1/moderation/admin/**").hasRole("ADMIN")
						.anyRequest().authenticated())
				.build();
	}

	private JwtAuthenticationConverter jwtAuthenticationConverter(JdbcTemplate jdbc) {
		JwtGrantedAuthoritiesConverter scopesConverter = new JwtGrantedAuthoritiesConverter();
		JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
		converter.setJwtGrantedAuthoritiesConverter(jwt -> {
			Collection<GrantedAuthority> authorities = new ArrayList<>();
			Collection<GrantedAuthority> scopes = scopesConverter.convert(jwt);
			if (scopes != null) {
				authorities.addAll(scopes);
			}
			Boolean isAdmin = jdbc.queryForObject(
					ACTIVE_ADMIN_ROLE_QUERY, Boolean.class, jwt.getSubject());
			if (Boolean.TRUE.equals(isAdmin)) {
				authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
			}
			return authorities;
		});
		return converter;
	}

	@Bean
	CorsConfigurationSource corsConfigurationSource(
			@Value("${ludo.cors.allowed-origins:http://localhost:8081,http://localhost:19006}") String origins) {
		var allowedOrigins = Arrays.stream(origins.split(","))
				.map(String::trim)
				.filter(origin -> !origin.isBlank())
				.toList();
		if (allowedOrigins.isEmpty() || allowedOrigins.contains("*")) {
			throw new IllegalStateException("CORS origins must contain explicit allowed origins");
		}
		CorsConfiguration configuration = new CorsConfiguration();
		configuration.setAllowedOrigins(allowedOrigins);
		configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		configuration.setAllowedHeaders(Arrays.asList("Authorization", "Content-Type", "X-App-Version", "X-Request-Id"));
		configuration.setExposedHeaders(Arrays.asList("Location", "Retry-After"));
		configuration.setAllowCredentials(true);
		configuration.setMaxAge(3600L);
		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", configuration);
		return source;
	}
}
