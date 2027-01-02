package com.ludo.backend.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ludo.backend.identity.GuestAccountService;
import com.ludo.backend.identity.GuestDtos;
import com.ludo.backend.identity.JwtService;
import com.ludo.backend.match.MatchRepository;
import com.ludo.backend.match.MatchService;
import com.ludo.backend.moderation.ModerationService;
import com.ludo.backend.realtime.RealtimeTicketService;
import com.ludo.backend.rooms.RoomRepository;
import com.ludo.backend.rooms.RoomService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"JWT_SECRET=test-only-signing-secret-with-32-bytes-minimum",
			"SESSION_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
			"ludo.match.timers.enabled=false",
			"spring.autoconfigure.exclude="
				+ "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
				+ "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
				+ "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,"
				+ "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
			"spring.main.lazy-initialization=true"
		})
@ActiveProfiles("dev")
class SecurityErrorDispatchIntegrationTest {
	private static final String GUEST_BODY =
			"{\"deviceId\":\"security-test-device\",\"displayName\":\"Player Two\"}";

	@LocalServerPort
	private int port;

	@org.springframework.beans.factory.annotation.Autowired
	private JwtService jwtService;

	private final HttpClient http = HttpClient.newHttpClient();

	@MockitoBean
	private GuestAccountService guests;

	@MockitoBean
	private MatchService matches;

	@MockitoBean
	private RoomService rooms;

	@MockitoBean
	private RealtimeTicketService tickets;

	@MockitoBean
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private MatchRepository matchRepository;

	@MockitoBean
	private RoomRepository roomRepository;

	@MockitoBean
	private ModerationService moderation;

	@Test
	void publicGuestCreationSucceedsWithoutAuthorization() throws Exception {
		when(guests.createOrResume(any(GuestDtos.GuestCreateRequest.class)))
				.thenReturn(new GuestDtos.SessionResponse(
						"account", "profile", "Player Two", "session", "access", "refresh", 900, "warning"));

		HttpResponse<String> response = send(postGuestRequest());

		assertEquals(HttpStatus.CREATED.value(), response.statusCode());
		verify(guests).createOrResume(
				new GuestDtos.GuestCreateRequest("security-test-device", "Player Two"));
	}

	@Test
	void protectedEndpointRejectsRequestWithoutCredentials() throws Exception {
		HttpResponse<String> response = send(HttpRequest.newBuilder()
				.uri(uri("/api/v1/profile"))
				.GET()
				.build());

		assertEquals(HttpStatus.UNAUTHORIZED.value(), response.statusCode());
	}

	@Test
	void sessionRevocationRequiresAuthentication() throws Exception {
		HttpResponse<String> response = send(HttpRequest.newBuilder()
				.uri(uri("/api/v1/auth/sessions/revoke"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"sessionId\":\"session-id\"}"))
				.build());

		assertEquals(HttpStatus.UNAUTHORIZED.value(), response.statusCode());
	}

	@Test
	void protectedEndpointRejectsInvalidBearerToken() throws Exception {
		HttpResponse<String> response = send(HttpRequest.newBuilder()
				.uri(uri("/api/v1/profile"))
				.header("Authorization", "Bearer not-a-valid-jwt")
				.GET()
				.build());

		assertEquals(HttpStatus.UNAUTHORIZED.value(), response.statusCode());
	}

	@Test
	void revokedSessionAccessTokenIsRejected() throws Exception {
		when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class), any(), any()))
				.thenReturn(Boolean.FALSE);
		String token = jwtService.createAccessToken("revoked-account", "revoked-session", 60);
		HttpResponse<String> response = send(HttpRequest.newBuilder()
				.uri(uri("/api/v1/profile"))
				.header("Authorization", "Bearer " + token)
				.GET()
				.build());

		assertEquals(HttpStatus.UNAUTHORIZED.value(), response.statusCode());
	}

	@Test
	void authenticatedNonAdminCannotReadModerationQueue() throws Exception {
		doAnswer(invocation -> invocation.<String>getArgument(0).contains("auth_sessions"))
				.when(jdbcTemplate).queryForObject(anyString(), eq(Boolean.class), any(Object[].class));
		String token = jwtService.createAccessToken("regular-account", "active-session", 60);
		HttpResponse<String> response = send(HttpRequest.newBuilder()
				.uri(uri("/api/v1/moderation/admin/reports"))
				.header("Authorization", "Bearer " + token)
				.GET()
				.build());

		assertEquals(HttpStatus.FORBIDDEN.value(), response.statusCode());
	}

	@Test
	void activeAdminRoleCanReadModerationQueue() throws Exception {
		doAnswer(invocation -> {
			String query = invocation.getArgument(0);
			return query.contains("auth_sessions") || query.contains("account_roles");
		}).when(jdbcTemplate).queryForObject(anyString(), eq(Boolean.class), any(Object[].class));
		when(moderation.openReports()).thenReturn(java.util.List.of());
		String token = jwtService.createAccessToken("admin-account", "admin-session", 60);
		HttpResponse<String> response = send(HttpRequest.newBuilder()
				.uri(uri("/api/v1/moderation/admin/reports"))
				.header("Authorization", "Bearer " + token)
				.GET()
				.build());

		assertEquals(HttpStatus.OK.value(), response.statusCode());
		verify(moderation).openReports();
	}

	@Test
	void errorDispatchDoesNotReplaceUnhandledGuestErrorWithUnauthorized() throws Exception {
		doThrow(new RuntimeException("test-only guest failure"))
				.when(guests).createOrResume(any(GuestDtos.GuestCreateRequest.class));

		HttpResponse<String> response = send(postGuestRequest());

		assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.value(), response.statusCode());
		verify(guests).createOrResume(
				new GuestDtos.GuestCreateRequest("security-test-device", "Player Two"));
	}

	private HttpRequest postGuestRequest() {
		return HttpRequest.newBuilder()
				.uri(uri("/api/v1/auth/guest"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(GUEST_BODY))
				.build();
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}
}
