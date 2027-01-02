package com.ludo.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.ludo.backend.identity.JwtService;
import com.ludo.backend.match.MatchRepository;
import com.ludo.backend.match.MatchService;
import com.ludo.backend.realtime.RealtimeTicketService;
import com.ludo.backend.rooms.RoomRepository;
import com.ludo.backend.rooms.RoomService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {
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
class LudoBackendApplicationTests {

	@Autowired
	private JwtService jwtService;

	@Autowired
	private JwtDecoder jwtDecoder;

	@Autowired
	private Environment environment;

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

	@BeforeEach
	void allowTheTestJwtSession() {
		when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class), any(), any()))
				.thenReturn(Boolean.TRUE);
	}

	@Test
	void contextLoads() {
	}

	@Test
	void devProfileUsesLocalJwtIssuerAndAudienceDefaults() {
		var decoded = jwtDecoder.decode(jwtService.createAccessToken("account", "session", 60));

		assertEquals("http://localhost:8080", decoded.getIssuer().toString());
		assertEquals("ludo-mobile", decoded.getAudience().getFirst());
		assertEquals(
				"jdbc:mysql://localhost:3306/ludo_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
				environment.getRequiredProperty("spring.datasource.url"));
		assertEquals("true", environment.getRequiredProperty("spring.flyway.enabled"));
	}

}
