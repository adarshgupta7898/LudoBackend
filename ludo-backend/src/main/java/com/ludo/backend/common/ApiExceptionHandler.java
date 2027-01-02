package com.ludo.backend.common;

import com.ludo.backend.identity.AccountDeletionService.AccountDeletionUnavailableException;
import com.ludo.backend.identity.AccountLifecycleException;
import com.ludo.backend.identity.AccountSwitchDtos;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
	public record ApiError(Instant timestamp, int status, String error, String message) {}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiError> validation(MethodArgumentNotValidException exception) {
		String message = exception.getBindingResult().getFieldErrors().stream()
				.findFirst()
				.map(error -> error.getField() + ": " + error.getDefaultMessage())
				.orElse("Validation failed");
		return ResponseEntity.badRequest().body(
				new ApiError(Instant.now(), 400, "BAD_REQUEST", message));
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ApiError> badRequest(IllegalArgumentException exception) {
		return ResponseEntity.badRequest().body(
				new ApiError(Instant.now(), 400, "BAD_REQUEST", exception.getMessage()));
	}

	@ExceptionHandler(IllegalStateException.class)
	public ResponseEntity<ApiError> conflict(IllegalStateException exception) {
		return ResponseEntity.status(HttpStatus.CONFLICT).body(
				new ApiError(Instant.now(), 409, "CONFLICT", exception.getMessage()));
	}

	@ExceptionHandler(AccountDeletionUnavailableException.class)
	public ResponseEntity<ApiError> accountDeletionUnavailable(AccountDeletionUnavailableException exception) {
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(
				new ApiError(Instant.now(), 503, "SERVICE_UNAVAILABLE", exception.getMessage()));
	}

	@ExceptionHandler(AccountLifecycleException.class)
	public ResponseEntity<AccountSwitchDtos.ErrorResponse> accountLifecycle(AccountLifecycleException exception) {
		return ResponseEntity.status(exception.getStatus()).body(new AccountSwitchDtos.ErrorResponse(
				Instant.now(),
				exception.getStatus().value(),
				exception.getCode(),
				exception.getMessage()));
	}
}
