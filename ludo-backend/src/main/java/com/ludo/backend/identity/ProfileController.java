package com.ludo.backend.identity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/profile")
public class ProfileController {
	private final PlayerProfileRepository profiles;

	public ProfileController(PlayerProfileRepository profiles) {
		this.profiles = profiles;
	}

	public record ProfileResponse(String accountId, String displayName, String avatarCode) {}
	public record UpdateProfileRequest(
			@NotBlank @Size(min = 3, max = 20) @Pattern(regexp = "[A-Za-z0-9 ]+") String displayName,
			@NotBlank @Size(max = 64) String avatarCode) {}

	@GetMapping
	public ProfileResponse get(@AuthenticationPrincipal Jwt jwt) {
		PlayerProfile profile = profiles.findById(jwt.getSubject()).orElseThrow();
		return new ProfileResponse(profile.getAccountId(), profile.getDisplayName(), profile.getAvatarCode());
	}

	@PutMapping
	public ProfileResponse update(@AuthenticationPrincipal Jwt jwt, @jakarta.validation.Valid @RequestBody UpdateProfileRequest request) {
		PlayerProfile profile = profiles.findById(jwt.getSubject()).orElseThrow();
		profile.setDisplayName(request.displayName().trim());
		profile.setAvatarCode(request.avatarCode());
		profiles.save(profile);
		return new ProfileResponse(profile.getAccountId(), profile.getDisplayName(), profile.getAvatarCode());
	}
}
