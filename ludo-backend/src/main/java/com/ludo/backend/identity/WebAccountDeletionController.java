package com.ludo.backend.identity;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/web/account-deletion")
public class WebAccountDeletionController {
	private static final String PAGE = """
			<!doctype html>
			<html lang="en">
			<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
			<meta name="robots" content="noindex,nofollow"><title>Delete Ludo account</title></head>
			<body><main><h1>Delete your Ludo account</h1>
			<p>Enter the one-time verification code generated in the Ludo app.</p>
			<p>If you no longer have access to the device, contact the support address published in the app.</p>
			<form method="post" action="/api/v1/web/account-deletion">
			<label for="code">Verification code</label>
			<input id="code" name="code" type="password" minlength="32" maxlength="128"
			autocomplete="off" required>
			<button type="submit">Submit deletion request</button></form></main></body></html>
			""";
	private static final String RESULT = """
			<!doctype html><html lang="en"><head><meta charset="utf-8">
			<meta name="robots" content="noindex,nofollow"><title>Deletion request</title></head>
			<body><main><h1>Deletion request received</h1>
			<p>If the supplied code was valid, the account and its sign-in data have been deleted.</p>
			</main></body></html>
			""";

	private final AccountDeletionService deletions;

	public WebAccountDeletionController(AccountDeletionService deletions) {
		this.deletions = deletions;
	}

	@GetMapping(produces = MediaType.TEXT_HTML_VALUE)
	public ResponseEntity<String> page() {
		return html(PAGE);
	}

	@PostMapping(consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
			produces = MediaType.TEXT_HTML_VALUE)
	public ResponseEntity<String> submit(@RequestParam(required = false) String code) {
		deletions.deleteGuestByVerificationCode(code);
		return html(RESULT);
	}

	private ResponseEntity<String> html(String body) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.TEXT_HTML);
		headers.setCacheControl(CacheControl.noStore());
		headers.set("Content-Security-Policy", "default-src 'none'; form-action 'self'; style-src 'self'");
		headers.set("X-Content-Type-Options", "nosniff");
		return ResponseEntity.ok().headers(headers).body(body);
	}
}
