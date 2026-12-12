package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import java.time.Clock;
import java.time.Instant;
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
import org.springframework.security.crypto.password.PasswordEncoder;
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
@DisplayName("Player Login & Session Integration Tests (AC-LOG-1 through AC-LOG-9, AC-NFR-1)")
class AuthIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  private final ObjectMapper objectMapper = new ObjectMapper();
  @Autowired private PlayerRepository playerRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private IdentityHashService identityHashService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;
  @Autowired private RateLimitFilter rateLimitFilter;

  @BeforeEach
  void setUp() {
    rateLimitFilter.reset();
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-LOG-1: Successful login with email or username returns RS256 JWT and refresh token")
  void loginWithEmailAndUsernameReturnsTokensAndUpdatesLastLogin() throws Exception {
    savePlayer("player1@example.com", "lucky_player", "StrongPass123!", PlayerStatus.ACTIVE);

    // First login with username: lastLoginAt is null
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"lucky_player\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(header().exists(RateLimitFilter.HEADER_LIMIT))
        .andExpect(header().exists(RateLimitFilter.HEADER_REMAINING))
        .andExpect(header().exists(RateLimitFilter.HEADER_RESET))
        .andExpect(jsonPath("$.accessToken").isNotEmpty())
        .andExpect(jsonPath("$.tokenType").value("Bearer"))
        .andExpect(jsonPath("$.expiresInSeconds").value(900))
        .andExpect(jsonPath("$.refreshToken").isNotEmpty())
        .andExpect(jsonPath("$.lastLoginAt").isEmpty());

    // Second login with email: lastLoginAt is populated with previous login timestamp
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"identifier\":\"player1@example.com\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.lastLoginAt").isNotEmpty());
  }

  @Test
  @DisplayName("AC-LOG-2 & AC-LOG-9: Unknown identifier and wrong password return identical 401")
  void loginUnknownIdentifierAndWrongPasswordReturnIdentical401() throws Exception {
    savePlayer("player2@example.com", "player_two", "StrongPass123!", PlayerStatus.ACTIVE);

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"nobody@example.com\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"player_two\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));
  }

  @Test
  @DisplayName("AC-LOG-3: 5 consecutive wrong passwords lock account for 15 minutes (423 Locked)")
  void loginFiveFailedAttemptsLocksAccount() throws Exception {
    savePlayer("lock@example.com", "lock_player", "StrongPass123!", PlayerStatus.ACTIVE);

    for (int i = 0; i < 5; i++) {
      rateLimitFilter.reset();
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"lock_player\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized());
    }

    rateLimitFilter.reset();
    // 6th attempt even with correct password returns 423 Locked + Retry-After
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"lock_player\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isLocked())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(jsonPath("$.errorCode").value("ACCOUNT_LOCKED"));
  }

  @Test
  @DisplayName(
      "AC-LOG-4: Internally self-excluded player is blocked at login with 403 SELF_EXCLUDED")
  void loginInternallySelfExcludedReturns403() throws Exception {
    Player player =
        savePlayer("excluded@example.com", "se_player", "StrongPass123!", PlayerStatus.ACTIVE);
    Instant now = clock.instant();
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            player.getId(),
            "excluded@example.com",
            "dummy-hash",
            "SIX_MONTHS",
            now.minusSeconds(60),
            now.plusSeconds(86400),
            true,
            now));

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"se_player\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
  }

  @Test
  @DisplayName(
      "AC-LOG-4: Login is blocked with 403 SELF_EXCLUDED when active self-exclusion matches"
          + " identity_hash under a different account")
  void loginBlockedByActiveIdentityHashSelfExclusionReturns403() throws Exception {
    Player excludedHolder =
        savePlayer(
            "holder@example.com", "excluded_holder", "StrongPass123!", PlayerStatus.SELF_EXCLUDED);
    Player secondAccount =
        savePlayer(
            "second-alias@example.com", "second_alias", "StrongPass123!", PlayerStatus.ACTIVE);
    Instant now = clock.instant();
    String idHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            excludedHolder.getId(),
            "holder@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(60),
            now.plusSeconds(86_400),
            true,
            now.minusSeconds(60)));

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"second_alias\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    assertThat(refreshTokenRepository.findAllByPlayerId(secondAccount.getId())).isEmpty();
    assertThat(complianceAuditLogRepository.findAll()).hasSize(1);
  }

  @Test
  @DisplayName("AC-LOG-4: Expired or inactive identity_hash self-exclusion does not block login")
  void loginAllowedWhenIdentityHashSelfExclusionIsExpiredOrInactive() throws Exception {
    Player formerHolder =
        savePlayer("former@example.com", "former_holder", "StrongPass123!", PlayerStatus.ACTIVE);
    savePlayer("active-alias@example.com", "active_alias", "StrongPass123!", PlayerStatus.ACTIVE);
    Instant now = clock.instant();
    String idHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");

    // Expired exclusion (active = true, expiresAt in the past)
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            formerHolder.getId(),
            "former@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(86_400),
            now.minusSeconds(60),
            true,
            now.minusSeconds(86_400)));

    // Inactive exclusion (active = false, future expiresAt)
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            formerHolder.getId(),
            "former@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(60),
            now.plusSeconds(86_400),
            false,
            now.minusSeconds(60)));

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"active_alias\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());
  }

  @Test
  @DisplayName("AC-LOG-5: GAMSTOP EXCLUDED transitions account to SELF_EXCLUDED and revokes tokens")
  void loginGamstopExcludedTransitionsAccountAndRevokesTokens() throws Exception {
    Player player =
        savePlayer(
            "gamstop-excluded@example.com", "gs_excluded", "StrongPass123!", PlayerStatus.ACTIVE);

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"gs_excluded\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"));

    Player updated = playerRepository.findById(player.getId()).orElseThrow();
    assertThat(updated.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);
    assertThat(complianceAuditLogRepository.findAll()).hasSize(1);
  }

  @Test
  @DisplayName("AC-LOG-6: GAMSTOP UNAVAILABLE fails closed with 503 COMPLIANCE_CHECK_UNAVAILABLE")
  void loginGamstopUnavailableReturns503() throws Exception {
    savePlayer(
        "gamstop-unavailable@example.com", "gs_unavail", "StrongPass123!", PlayerStatus.ACTIVE);

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"gs_unavail\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("COMPLIANCE_CHECK_UNAVAILABLE"));
  }

  @Test
  @DisplayName("AC-LOG-7: Refresh rotates token and replay of revoked token revokes all sessions")
  void refreshRotatesTokenAndDetectsReuse() throws Exception {
    savePlayer("rotate@example.com", "rotate_player", "StrongPass123!", PlayerStatus.ACTIVE);

    MvcResult loginResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"rotate_player\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String r1 =
        objectMapper
            .readTree(loginResult.getResponse().getContentAsString())
            .get("refreshToken")
            .asText();

    // Rotate R1 -> R2
    MvcResult refreshResult =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"refreshToken\":\"" + r1 + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String r2 =
        objectMapper
            .readTree(refreshResult.getResponse().getContentAsString())
            .get("refreshToken")
            .asText();
    assertThat(r2).isNotEqualTo(r1);

    // Replay R1 -> 401 and revokes R2 as well
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + r1 + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("INVALID_REFRESH_TOKEN"));

    // R2 must now also be revoked
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + r2 + "\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName(
      "AC-LOG-4 & AC-LOG-7: Refresh is blocked with 403 SELF_EXCLUDED when active self-exclusion"
          + " matches identity_hash under another account")
  void refreshBlockedByActiveIdentityHashSelfExclusionReturns403() throws Exception {
    Player excludedHolder =
        savePlayer(
            "holder-refresh@example.com",
            "excluded_holder_refresh",
            "StrongPass123!",
            PlayerStatus.SELF_EXCLUDED);
    savePlayer("alias-refresh@example.com", "alias_refresh", "StrongPass123!", PlayerStatus.ACTIVE);

    // Log in as the ACTIVE alias account before the other account's exclusion is active
    MvcResult loginResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"alias_refresh\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String refreshToken =
        objectMapper
            .readTree(loginResult.getResponse().getContentAsString())
            .get("refreshToken")
            .asText();

    // Activate self-exclusion on the other account sharing the same identity_hash
    Instant now = clock.instant();
    String idHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            excludedHolder.getId(),
            "holder-refresh@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(60),
            now.plusSeconds(86_400),
            true,
            now.minusSeconds(60)));

    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
  }

  @Test
  @DisplayName(
      "AC-LOG-4 & AC-LOG-7: Refresh succeeds when identity_hash self-exclusion is expired or"
          + " inactive")
  void refreshAllowedWhenIdentityHashSelfExclusionIsExpiredOrInactive() throws Exception {
    Player formerHolder =
        savePlayer(
            "former-refresh@example.com",
            "former_holder_refresh",
            "StrongPass123!",
            PlayerStatus.ACTIVE);
    savePlayer(
        "active-alias-refresh@example.com",
        "active_alias_refresh",
        "StrongPass123!",
        PlayerStatus.ACTIVE);

    Instant now = clock.instant();
    String idHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");

    // Expired exclusion
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            formerHolder.getId(),
            "former-refresh@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(86_400),
            now.minusSeconds(60),
            true,
            now.minusSeconds(86_400)));

    // Inactive exclusion
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            formerHolder.getId(),
            "former-refresh@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(60),
            now.plusSeconds(86_400),
            false,
            now.minusSeconds(60)));

    MvcResult loginResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"identifier\":\"active_alias_refresh\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String refreshToken =
        objectMapper
            .readTree(loginResult.getResponse().getContentAsString())
            .get("refreshToken")
            .asText();

    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());
  }

  @Test
  @DisplayName("AC-LOG-8: Explicit logout revokes refresh token and returns 204")
  void logoutRevokesRefreshToken() throws Exception {
    savePlayer("logout@example.com", "logout_player", "StrongPass123!", PlayerStatus.ACTIVE);

    MvcResult loginResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"logout_player\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode body = objectMapper.readTree(loginResult.getResponse().getContentAsString());
    String accessToken = body.get("accessToken").asText();
    String refreshToken = body.get("refreshToken").asText();

    // Unauthenticated logout returns 401
    mockMvc
        .perform(
            post("/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
        .andExpect(status().isUnauthorized());

    // Authenticated logout returns 204
    mockMvc
        .perform(
            post("/v1/auth/logout")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
        .andExpect(status().isNoContent());

    // Subsequent refresh fails with 401
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName(
      "AC-NFR-1: Exceeding 5 login requests per minute returns 429 with rate limit headers")
  void loginExceedingRateLimitReturns429() throws Exception {
    for (int i = 0; i < 5; i++) {
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"unknown_user\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized());
    }

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"unknown_user\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  @Test
  @DisplayName("OpenAPI 3.1 spec documents /v1/auth/login, /v1/auth/refresh, and /v1/auth/logout")
  void openApiDocsIncludeAuthEndpoints() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/v1/auth/login'].post.operationId").value("loginPlayer"))
        .andExpect(
            jsonPath("$.paths['/v1/auth/refresh'].post.operationId").value("refreshAuthToken"))
        .andExpect(jsonPath("$.paths['/v1/auth/logout'].post.operationId").value("logoutPlayer"));
  }

  private Player savePlayer(
      String email, String username, String rawPassword, PlayerStatus status) {
    return playerRepository.save(
        new Player(
            UUID.randomUUID(),
            "Jane",
            "Doe",
            LocalDate.of(1992, 5, 14),
            "10 Downing Street",
            "London",
            "SW1A 2AA",
            "GB",
            email,
            username,
            java.util.Objects.requireNonNull(passwordEncoder.encode(rawPassword)),
            status,
            clock.instant()));
  }
}
