package com.ludo.backend.match;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class RematchClientCompatibilityTest {
	@Test
	void requiresMinimumVersionAndRejectsMissingInvalidOrOlderClientVersions() {
		RematchClientCompatibility compatibility = new RematchClientCompatibility("2.4.1");

		assertDoesNotThrow(() -> compatibility.requireSupported("2.4.1"));
		assertDoesNotThrow(() -> compatibility.requireSupported("2.5.0"));
		assertEquals("CLIENT_VERSION_UNSUPPORTED",
				assertThrows(RematchClientCompatibility.ClientVersionRejectedException.class,
						() -> compatibility.requireSupported(null)).code());
		assertEquals("CLIENT_VERSION_UNSUPPORTED",
				assertThrows(RematchClientCompatibility.ClientVersionRejectedException.class,
						() -> compatibility.requireSupported("2.4")).code());
		assertEquals("CLIENT_VERSION_UNSUPPORTED",
				assertThrows(RematchClientCompatibility.ClientVersionRejectedException.class,
						() -> compatibility.requireSupported("2.4.0")).code());
	}

	@Test
	void missingOrInvalidMinimumVersionFailsClosed() {
		for (String minimum : new String[] { null, "", "not-a-version" }) {
			RematchClientCompatibility compatibility = new RematchClientCompatibility(minimum);

			assertEquals("REMATCH_DISABLED",
					assertThrows(RematchClientCompatibility.ClientVersionRejectedException.class,
							() -> compatibility.requireSupported("99.0.0")).code());
		}
	}
}
