package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.shared.security.CookieAuthCsrfFilter;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Self-Exclusion Integration Tests (AC-SE-1, AC-SE-2, AC-SE-3, AC-SE-4, AC-SE-7)")
class SelfExclusionIntegrationTest {

  private static final String DEV_ORIGIN = "http://localhost:5173";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private IdentityHashService identityHashService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-SE-1: Temporary SIX_MONTHS self-exclusion returns 201, revokes sessions, logs audit, and"
          + " immediately blocks old JWT with 403")
  void temporarySelfExclusionActivatesAndImmediatelyBlocksOldJwt() throws Exception {
    Player player = saveActivePlayer("se1@example.com", "se_player_1", "StrongPass123!");
    AuthService.AuthSessionResult session1 =
        authService.login(new LoginRequest("se_player_1", "StrongPass123!"));
    AuthService.AuthSessionResult session2 =
        authService.login(new LoginRequest("se_player_1", "StrongPass123!"));
    String accessToken = session1.tokenResponse().accessToken();

    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"StrongPass123!\"}"))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("__Secure-casino_rt=")))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/v1/auth")))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Secure")))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Strict")))
        .andExpect(jsonPath("$.selfExclusionId").isNotEmpty())
        .andExpect(jsonPath("$.duration").value("SIX_MONTHS"))
        .andExpect(jsonPath("$.startsAt").isNotEmpty())
        .andExpect(jsonPath("$.expiresAt").isNotEmpty());

    // Verify DB state atomicity: self_exclusions, players.status, refresh_tokens, audit log
    List<SelfExclusion> exclusions = selfExclusionRepository.findAll();
    assertThat(exclusions).hasSize(1);
    SelfExclusion se = exclusions.getFirst();
    assertThat(se.getPlayerId()).isEqualTo(player.getId());
    assertThat(se.getEmailNormalized()).isEqualTo("se1@example.com");
    assertThat(se.getIdentityHash())
        .isEqualTo(
            identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA"));
    assertThat(se.getDuration()).isEqualTo("SIX_MONTHS");
    assertThat(se.isActive()).isTrue();
    assertThat(se.getExpiresAt())
        .isEqualTo(se.getStartsAt().atOffset(ZoneOffset.UTC).plusMonths(6).toInstant());

    Player updated = playerRepository.findById(player.getId()).orElseThrow();
    assertThat(updated.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);

    List<RefreshToken> tokens = refreshTokenRepository.findAllByPlayerId(player.getId());
    assertThat(tokens).hasSize(2).allMatch(RefreshToken::isRevoked);

    assertThat(complianceAuditLogRepository.findAll())
        .anySatisfy(log -> {
          assertThat(log.getCheckType()).isEqualTo(ComplianceCheckType.INTERNAL_SELF_EXCLUSION);
          assertThat(log.getOutcome()).isEqualTo(ComplianceOutcome.SELF_EXCLUSION_ACTIVATED);
          assertThat(log.getPlayerId()).isEqualTo(player.getId());
        });

    // Immediate enforcement: old JWT to /v1/wallets/me returns 403 SELF_EXCLUDED + ClearCookie
    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    // Old refresh cookie is also rejected (revoked + player excluded)
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, DEV_ORIGIN)
                .header(
                    CookieAuthCsrfFilter.CLIENT_HEADER_NAME,
                    CookieAuthCsrfFilter.EXPECTED_CLIENT_VALUE)
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, session2.refreshToken())))
        .andExpect(status().isUnauthorized());

    // Subsequent login is rejected with 403 SELF_EXCLUDED
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"se_player_1\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
  }

  @Test
  @DisplayName(
      "AC-SE-2 & AC-SE-4: PERMANENT self-exclusion returns expiresAt=null and blocks"
          + " re-registration with same identity")
  void permanentSelfExclusionReturnsNullExpiresAtAndBlocksReRegistration() throws Exception {
    Player player = saveActivePlayer("perm@example.com", "perm_player", "StrongPass123!");
    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("perm_player", "StrongPass123!"));

    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(
                    HttpHeaders.AUTHORIZATION, "Bearer " + session.tokenResponse().accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"PERMANENT\",\"currentPassword\":\"StrongPass123!\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.duration").value("PERMANENT"))
        .andExpect(jsonPath("$.expiresAt").value(nullValue()));

    SelfExclusion se = selfExclusionRepository.findAll().getFirst();
    assertThat(se.getExpiresAt()).isNull();
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
        .hasSize(1)
        .allMatch(RefreshToken::isRevoked);

    // AC-SE-4: Re-registration with brand-new email/username but same identity is rejected (403)
    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "firstName": "jane",
                      "lastName": "DOE",
                      "dateOfBirth": "1992-05-14",
                      "addressLine1": "99 New Road",
                      "city": "London",
                      "postcode": "sw1a2aa",
                      "country": "GB",
                      "email": "brandnew@example.com",
                      "username": "brand_new_user",
                      "password": "StrongPass123!"
                    }
                    """))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
  }

  @Test
  @DisplayName(
      "AC-SE-3: Wrong currentPassword returns 401 INVALID_CREDENTIALS and keeps player ACTIVE")
  void wrongPasswordReturns401AndLeavesPlayerActive() throws Exception {
    Player player = saveActivePlayer("wrongpw@example.com", "wrongpw_player", "StrongPass123!");
    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("wrongpw_player", "StrongPass123!"));

    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(
                    HttpHeaders.AUTHORIZATION, "Bearer " + session.tokenResponse().accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"ONE_YEAR\",\"currentPassword\":\"WrongPass999!\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

    assertThat(selfExclusionRepository.count()).isZero();
    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.ACTIVE);
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
        .hasSize(1)
        .noneMatch(RefreshToken::isRevoked);
  }

  @Test
  @DisplayName("Validation errors on self-exclusion request return 400 VALIDATION_ERROR")
  void invalidPayloadReturns400() throws Exception {
    saveActivePlayer("val@example.com", "val_player", "StrongPass123!");
    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("val_player", "StrongPass123!"));

    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(
                    HttpHeaders.AUTHORIZATION, "Bearer " + session.tokenResponse().accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"short\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
  }

  @Test
  @DisplayName(
      "AC-SE-7: No PATCH, PUT, or DELETE routes exist for self-exclusions (405 / 404) and record"
          + " remains unchanged")
  void patchPutDeleteRoutesAreRejected() throws Exception {
    Player activePlayer = saveActivePlayer("active7@example.com", "active_7", "StrongPass123!");
    AuthService.AuthSessionResult activeSession =
        authService.login(new LoginRequest("active_7", "StrongPass123!"));
    String activeJwt = activeSession.tokenResponse().accessToken();

    // Collection endpoint only supports POST -> PATCH/PUT/DELETE return 405 Method Not Allowed
    mockMvc
        .perform(
            patch("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isMethodNotAllowed());
    mockMvc
        .perform(
            put("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isMethodNotAllowed());
    mockMvc
        .perform(
            delete("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isMethodNotAllowed());

    // Item sub-path does not exist -> PATCH/PUT/DELETE return 404 Not Found
    String itemPath = "/v1/players/me/self-exclusions/" + UUID.randomUUID();
    mockMvc
        .perform(patch(itemPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isNotFound());
    mockMvc
        .perform(put(itemPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isNotFound());
    mockMvc
        .perform(delete(itemPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isNotFound());

    // Self-exclude and confirm DELETE with the excluded player's JWT is rejected & record intact
    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"TWO_YEARS\",\"currentPassword\":\"StrongPass123!\"}"))
        .andExpect(status().isCreated());
    SelfExclusion saved = selfExclusionRepository.findAll().getFirst();

    mockMvc
        .perform(
            delete("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
        .andExpect(status().isForbidden());

    SelfExclusion after = selfExclusionRepository.findById(saved.getId()).orElseThrow();
    assertThat(after.isActive()).isTrue();
    assertThat(after.getDuration()).isEqualTo("TWO_YEARS");
    assertThat(after.getPlayerId()).isEqualTo(activePlayer.getId());
  }

  @Test
  @DisplayName("OpenAPI /v3/api-docs in dev profile documents POST /v1/players/me/self-exclusions")
  void openApiDocsIncludeSelfExclusionEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.paths['/v1/players/me/self-exclusions'].post.operationId")
                .value("selfExcludePlayer"))
        .andExpect(jsonPath("$.components.schemas.SelfExclusionRequest").exists())
        .andExpect(jsonPath("$.components.schemas.SelfExclusionResponse").exists())
        .andExpect(
            jsonPath("$.components.schemas.SelfExclusionRequest.properties.duration.enum.length()")
                .value(5));
  }

  private Player saveActivePlayer(String email, String username, String rawPassword) {
    Instant now = clock.instant();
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
            Objects.requireNonNull(passwordEncoder.encode(rawPassword)),
            PlayerStatus.ACTIVE,
            now.minusSeconds(3600)));
  }
}
