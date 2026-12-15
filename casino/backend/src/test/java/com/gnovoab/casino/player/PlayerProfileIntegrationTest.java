package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Player Profile Integration Tests (AC-SITE-2, AC-SITE-4, board #18)")
class PlayerProfileIntegrationTest {

  private static final Instant CREATED_AT = Instant.parse("2026-12-11T10:15:00Z");
  private static final String PASSWORD_HASH = "$2a$10$profileHashValueThatMustNeverLeak1234567890";
  private static final List<String> CONTRACT_FIELDS =
      List.of("playerId", "email", "username", "firstName", "lastName", "status", "createdAt");

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private JwtService jwtService;

  @BeforeEach
  void setUp() {
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-SITE-2/AC-SITE-4: ACTIVE player receives 200 with exactly the PlayerProfileResponse"
          + " contract fields and no password, hash, or non-contract PII")
  void activePlayerReceivesExactContractProfile() throws Exception {
    Player player = savePlayer("profile@example.com", "profile_user", PlayerStatus.ACTIVE);
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    MvcResult result =
        mockMvc
            .perform(
                get("/v1/players/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.playerId").value(player.getId().toString()))
            .andExpect(jsonPath("$.email").value("profile@example.com"))
            .andExpect(jsonPath("$.username").value("profile_user"))
            .andExpect(jsonPath("$.firstName").value("Jane"))
            .andExpect(jsonPath("$.lastName").value("Doe"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.createdAt").value("2026-12-11T10:15:00Z"))
            .andReturn();

    // Exact contract shape: returning the Player entity (or any extra field) fails here.
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    List<String> fieldNames = new ArrayList<>();
    body.fieldNames().forEachRemaining(fieldNames::add);
    assertThat(fieldNames).containsExactlyInAnyOrderElementsOf(CONTRACT_FIELDS);

    String rawBody = result.getResponse().getContentAsString();
    for (String forbiddenField :
        List.of(
            "password",
            "passwordHash",
            "dateOfBirth",
            "addressLine1",
            "city",
            "postcode",
            "country",
            "failedLoginAttempts",
            "lockedUntil",
            "lastLoginAt",
            "identityHash",
            "accessToken",
            "refreshToken")) {
      assertThat(body.has(forbiddenField)).as("field %s must be absent", forbiddenField).isFalse();
    }
    assertThat(rawBody)
        .doesNotContain(PASSWORD_HASH)
        .doesNotContain("10 Downing St")
        .doesNotContain("1990-05-15")
        .doesNotContain(accessToken);
  }

  @Test
  @DisplayName("AC-SITE-2: unauthenticated request receives canonical 401 UNAUTHORIZED")
  void unauthenticatedRequestReceives401() throws Exception {
    savePlayer("guest-target@example.com", "some_user", PlayerStatus.ACTIVE);

    mockMvc
        .perform(get("/v1/players/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://casino.gnovoab.com/errors/unauthorized"))
        .andExpect(jsonPath("$.title").value("Unauthorized"))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(
            jsonPath("$.detail").value("Missing, invalid, or expired authentication credentials."))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("AC-SITE-4: SELF_EXCLUDED player with valid JWT receives 403 SELF_EXCLUDED")
  void selfExcludedPlayerReceives403() throws Exception {
    Player excluded =
        savePlayer("excluded-profile@example.com", "excl_user", PlayerStatus.SELF_EXCLUDED);
    String accessToken = jwtService.issueAccessToken(excluded.getId(), excluded.getUsername());

    mockMvc
        .perform(get("/v1/players/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://casino.gnovoab.com/errors/self-excluded"))
        .andExpect(jsonPath("$.title").value("Self-Excluded"))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.detail").value("Account is blocked due to active self-exclusion."))
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(
            header()
                .string(
                    HttpHeaders.SET_COOKIE, containsString(RefreshCookieSupport.COOKIE_NAME + "=")))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
        .andExpect(content().string(not(containsString("profile@example.com"))))
        .andExpect(jsonPath("$.email").doesNotExist());
  }

  @Test
  @DisplayName("Valid JWT for a missing player fails closed with 401 UNAUTHORIZED")
  void missingPlayerReceives401() throws Exception {
    String accessToken = jwtService.issueAccessToken(UUID.randomUUID(), "ghost_user");

    mockMvc
        .perform(get("/v1/players/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("Invalid Bearer token receives canonical 401 UNAUTHORIZED")
  void invalidTokenReceives401() throws Exception {
    mockMvc
        .perform(get("/v1/players/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("OpenAPI /v3/api-docs documents GET /v1/players/me with contract schema")
  void openApiDocsIncludeProfileEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/v1/players/me'].get.operationId").value("getCurrentPlayer"))
        .andExpect(jsonPath("$.components.schemas.PlayerProfileResponse").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.playerId").exists())
        .andExpect(jsonPath("$.components.schemas.PlayerProfileResponse.properties.email").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.username").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.firstName").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.lastName").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.status").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.createdAt").exists())
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.length()").value(7))
        .andExpect(
            jsonPath("$.components.schemas.PlayerProfileResponse.properties.passwordHash")
                .doesNotExist());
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
            PASSWORD_HASH,
            status,
            CREATED_AT);
    return playerRepository.saveAndFlush(player);
  }
}
