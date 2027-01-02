package com.ludo.backend.match;

import java.math.BigInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class RematchClientCompatibility {
	private static final Logger LOGGER = LoggerFactory.getLogger(RematchClientCompatibility.class);
	private static final Pattern VERSION_PATTERN = Pattern.compile(
			"(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)");
	private final Version minimumVersion;

	public RematchClientCompatibility(
			@Value("${ludo.rematch.minimum-client-version:}") String configuredMinimumVersion) {
		if (configuredMinimumVersion == null || configuredMinimumVersion.isBlank()) {
			minimumVersion = null;
			LOGGER.warn("Rematch commands are disabled until a minimum client version is configured");
			return;
		}
		minimumVersion = parse(configuredMinimumVersion.trim());
		if (minimumVersion == null) {
			LOGGER.error("Rematch commands are disabled because the configured minimum client version is invalid");
		}
	}

	public void requireSupported(String clientVersion) {
		if (minimumVersion == null) {
			throw new ClientVersionRejectedException("REMATCH_DISABLED");
		}
		Version reportedVersion = parse(clientVersion);
		if (reportedVersion == null || reportedVersion.compareTo(minimumVersion) < 0) {
			throw new ClientVersionRejectedException("CLIENT_VERSION_UNSUPPORTED");
		}
	}

	private Version parse(String value) {
		if (value == null) {
			return null;
		}
		Matcher matcher = VERSION_PATTERN.matcher(value);
		if (!matcher.matches()) {
			return null;
		}
		try {
			return new Version(new BigInteger(matcher.group(1)),
					new BigInteger(matcher.group(2)), new BigInteger(matcher.group(3)));
		} catch (NumberFormatException exception) {
			return null;
		}
	}

	private record Version(BigInteger major, BigInteger minor, BigInteger patch)
			implements Comparable<Version> {
		@Override
		public int compareTo(Version other) {
			int result = major.compareTo(other.major);
			if (result == 0) result = minor.compareTo(other.minor);
			if (result == 0) result = patch.compareTo(other.patch);
			return result;
		}
	}

	public static final class ClientVersionRejectedException extends RuntimeException {
		private final String code;

		public ClientVersionRejectedException(String code) {
			super("Rematch is unavailable for this client version");
			this.code = code;
		}

		public String code() {
			return code;
		}
	}
}
