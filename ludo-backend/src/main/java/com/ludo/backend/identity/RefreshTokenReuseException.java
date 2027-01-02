package com.ludo.backend.identity;

public class RefreshTokenReuseException extends IllegalArgumentException {
	public RefreshTokenReuseException(String message) {
		super(message);
	}
}
