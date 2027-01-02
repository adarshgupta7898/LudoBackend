package com.ludo.backend.identity;

import java.io.Serializable;
import java.util.Arrays;
import java.util.Objects;

public class RefreshRotationId implements Serializable {
	private String sessionId;
	private byte[] oldTokenHash;

	protected RefreshRotationId() {}

	public RefreshRotationId(String sessionId, byte[] oldTokenHash) {
		this.sessionId = sessionId;
		this.oldTokenHash = oldTokenHash;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof RefreshRotationId id
				&& Objects.equals(sessionId, id.sessionId)
				&& Arrays.equals(oldTokenHash, id.oldTokenHash);
	}

	@Override
	public int hashCode() {
		return 31 * Objects.hashCode(sessionId) + Arrays.hashCode(oldTokenHash);
	}
}
