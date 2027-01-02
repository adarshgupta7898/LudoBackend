package com.ludo.backend.identity;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class RequiredEnvironmentConfigurationTest {
	private static final String TEST_JWT_SECRET = "test-only-signing-secret-with-32-bytes-minimum";
	private static final String TEST_SESSION_ENCRYPTION_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
	private static final String LOCAL_ISSUER = "http://localhost:8080";
	private static final String LOCAL_AUDIENCE = "ludo-mobile";

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withUserConfiguration(CryptoConsumers.class);

	@Test
	void jwtSecretIsRequired() {
		contextRunner
				.withPropertyValues(
						"SESSION_ENCRYPTION_KEY=" + TEST_SESSION_ENCRYPTION_KEY,
						"ludo.security.jwt.issuer=" + LOCAL_ISSUER,
						"ludo.security.jwt.audience=" + LOCAL_AUDIENCE)
				.run(context -> assertMissingProperty(context.getStartupFailure(), "JWT_SECRET"));
	}

	@Test
	void sessionEncryptionKeyIsRequired() {
		contextRunner
				.withPropertyValues(
						"JWT_SECRET=" + TEST_JWT_SECRET,
						"ludo.security.jwt.issuer=" + LOCAL_ISSUER,
						"ludo.security.jwt.audience=" + LOCAL_AUDIENCE)
				.run(context -> assertMissingProperty(
						context.getStartupFailure(), "SESSION_ENCRYPTION_KEY"));
	}

	@Test
	void developmentDatasourcePasswordIsRequired() throws IOException {
		var profileProperties = new YamlPropertySourceLoader()
				.load("dev", new ClassPathResource("application-dev.yml"))
				.getFirst();
		MockEnvironment environment = new MockEnvironment();
		environment.getPropertySources().addFirst(profileProperties);

		assertMissingEnvironmentVariable(environment, "spring.datasource.password", "DB_PASSWORD");
	}

	@Test
	void productionDatasourceRequiresConnectionVariables() throws IOException {
		var profileProperties = new YamlPropertySourceLoader()
				.load("prod", new ClassPathResource("application-prod.yml"))
				.getFirst();
		MockEnvironment environment = new MockEnvironment();
		environment.getPropertySources().addFirst(profileProperties);

		assertMissingEnvironmentVariable(environment, "spring.datasource.url", "DB_URL");
		assertMissingEnvironmentVariable(environment, "spring.datasource.username", "DB_USERNAME");
		assertMissingEnvironmentVariable(environment, "spring.datasource.password", "DB_PASSWORD");
		assertMissingEnvironmentVariable(environment, "spring.flyway.user", "DB_MIGRATION_USERNAME");
		assertMissingEnvironmentVariable(environment, "spring.flyway.password", "DB_MIGRATION_PASSWORD");
		assertMissingEnvironmentVariable(environment, "ludo.cors.allowed-origins", "CORS_ALLOWED_ORIGINS");
		assertEquals("VERIFY_IDENTITY",
				environment.getProperty("spring.datasource.hikari.data-source-properties.sslMode"));
	}

	private void assertMissingEnvironmentVariable(
			MockEnvironment environment, String propertyName, String variableName) {
		IllegalArgumentException failure = assertThrows(
				IllegalArgumentException.class,
				() -> environment.getRequiredProperty(propertyName));
		assertTrue(failure.getMessage().contains(variableName));
	}

	private void assertMissingProperty(Throwable failure, String propertyName) {
		assertNotNull(failure);
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause.getMessage() != null && cause.getMessage().contains(propertyName)) {
				return;
			}
		}
		throw new AssertionError("Expected missing required property " + propertyName, failure);
	}

	@Configuration(proxyBeanMethods = false)
	@Import({ JwtService.class, SecretCipher.class })
	static class CryptoConsumers {}
}
