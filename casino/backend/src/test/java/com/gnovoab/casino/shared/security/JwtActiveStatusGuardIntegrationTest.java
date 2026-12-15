package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("JWT ACTIVE-Status Guard & 404 Handling Integration Tests (AC-SE-1, AC-SE-7)")
class JwtActiveStatusGuardIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private JwtService jwtService;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-SE-1: SELF_EXCLUDED player presenting valid JWT receives 403 SELF_EXCLUDED with"
          + " ClearCookie and short-circuit CORS headers")
  void selfExcludedPlayerWithValidJwtGets403AndClearCookie() throws Exception {
    Player excluded =
        savePlayer("excluded@example.com", "excluded_user", PlayerStatus.SELF_EXCLUDED);
    String accessToken = jwtService.issueAccessToken(excluded.getId(), excluded.getUsername());

    mockMvc
        .perform(
            get("/v1/unmapped-protected-route")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(
            header()
                .string(
                    HttpHeaders.SET_COOKIE,
                    allOf(
                        containsString(RefreshCookieSupport.COOKIE_NAME + "="),
                        containsString("Max-Age=0"))))
        .andExpect(
            header()
                .string(
                    HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN))
        .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("Origin")))
        .andExpect(result ->
            assertThat(
                    result.getResponse().getHeaders(HttpHeaders.VARY).stream()
                        .filter("Origin"::equals)
                        .count())
                .isEqualTo(1L));
  }

  @Test
  @DisplayName("Same JWT: ACTIVE passes, then SELF_EXCLUDED is blocked live with 403")
  void activeToSelfExcludedTransitionWithSameJwt() throws Exception {
    Player player = savePlayer("flip@example.com", "flip_user", PlayerStatus.ACTIVE);
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    mockMvc
        .perform(
            get("/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isNotFound());

    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(player);

    mockMvc
        .perform(
            get("/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
  }

  @Test
  @DisplayName("Stale Bearer JWT of a SELF_EXCLUDED player does not short-circuit public routes")
  void staleBearerDoesNotShortCircuitPublicRoutes() throws Exception {
    Player excluded = savePlayer("stale@example.com", "stale_user", PlayerStatus.SELF_EXCLUDED);
    String bearer = "Bearer " + jwtService.issueAccessToken(excluded.getId(), "stale_user");
    String origin = CorsProperties.DEFAULT_ALLOWED_ORIGIN;

    mockMvc
        .perform(get("/v1/lobby/games").header(HttpHeaders.AUTHORIZATION, bearer))
        // Public lobby catalog (board #20): the stale Bearer is ignored, never short-circuited.
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.games.length()").value(8))
        .andExpect(content().string(not(containsString("SELF_EXCLUDED"))));
    mockMvc
        .perform(get("/actuator/health").header(HttpHeaders.AUTHORIZATION, bearer))
        .andExpect(status().isOk());
    for (String path : new String[] {"/v1/auth/refresh", "/v1/auth/logout", "/v1/auth/login"}) {
      mockMvc
          .perform(
              post(path)
                  .header(HttpHeaders.AUTHORIZATION, bearer)
                  .header(HttpHeaders.ORIGIN, origin)
                  .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{}"))
          .andExpect(content().string(not(containsString("SELF_EXCLUDED"))));
    }
  }

  @Test
  @DisplayName(
      "AC-SE-7: ACTIVE player presenting valid JWT to an unmapped path receives 404 NOT_FOUND"
          + " ProblemDetail instead of 500")
  void activePlayerHittingUnmappedPathGets404ProblemDetail() throws Exception {
    Player active = savePlayer("active@example.com", "active_user", PlayerStatus.ACTIVE);
    String accessToken = jwtService.issueAccessToken(active.getId(), active.getUsername());

    mockMvc
        .perform(
            get("/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
  }

  @Test
  @DisplayName("Valid JWT for a deleted/missing player fails closed with 401 UNAUTHORIZED")
  void missingPlayerWithValidJwtGets401Unauthorized() throws Exception {
    String accessToken = jwtService.issueAccessToken(UUID.randomUUID(), "ghost_player");

    mockMvc
        .perform(
            get("/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  private Player savePlayer(String email, String username, PlayerStatus status) {
    Player player =
        new Player(
            UUID.randomUUID(),
            "Jane",
            "Doe",
            LocalDate.of(1990, 5, 15),
            "10 Downing St",
            "London",
            "SW1A 2AA",
            "GB",
            email,
            username,
            "$2a$10$dummyhashfortestingonly123456789012345678901234567890",
            status,
            clock.instant());
    return playerRepository.saveAndFlush(player);
  }
}
