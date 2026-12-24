package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.CookieAuthCsrfFilter;
import com.gnovoab.casino.shared.security.CorsProperties;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import com.gnovoab.casino.shared.web.AccountLoginRateLimiter;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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
@Import(AuthIntegrationTest.FixedClockConfig.class)
@DisplayName(
    "Player Login & Session Integration Tests (AC-LOG-1 through AC-LOG-9, AC-NFR-1, ADR-005)")
class AuthIntegrationTest {

  private static final String ALLOWED_ORIGIN = CorsProperties.DEFAULT_ALLOWED_ORIGIN;

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private IdentityHashService identityHashService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;
  @Autowired private RateLimitFilter rateLimitFilter;
  @Autowired private AccountLoginRateLimiter accountLoginRateLimiter;

  private void resetRateLimits() {
    rateLimitFilter.reset();
    accountLoginRateLimiter.reset();
  }

  @BeforeEach
  void setUp() {
    resetRateLimits();
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-LOG-1 & ADR-005: Successful login returns accessToken in body (no refreshToken), sets"
          + " host-only __Secure-casino_rt cookie, emits Cache-Control: no-store, and ignores"
          + " incoming refresh cookie")
  void loginWithEmailAndUsernameReturnsCookieAndOmitsRefreshTokenFromBody() throws Exception {
    savePlayer("player1@example.com", "lucky_player", "StrongPass123!", PlayerStatus.ACTIVE);

    // First login with username (including a stale incoming cookie that must be ignored)
    MvcResult firstLogin =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_stale_ignored"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"lucky_player\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().exists(RateLimitFilter.HEADER_LIMIT))
            .andExpect(header().exists(RateLimitFilter.HEADER_REMAINING))
            .andExpect(header().exists(RateLimitFilter.HEADER_RESET))
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.expiresInSeconds").value(900))
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andExpect(jsonPath("$.lastLoginAt").isEmpty())
            .andReturn();

    String setCookie = firstLogin.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertRefreshCookieAttributes(setCookie);
    assertThat(extractCookieValue(setCookie)).isNotEqualTo("rt_stale_ignored");

    // Second login with email: lastLoginAt is populated with previous login timestamp
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"identifier\":\"player1@example.com\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.refreshToken").doesNotExist())
        .andExpect(jsonPath("$.lastLoginAt").isNotEmpty());
  }

  @Test
  @DisplayName(
      "AC-LOG-2, AC-LOG-9 & ADR-005: Unknown identifier and wrong password return identical 401"
          + " with Cache-Control: no-store and no Set-Cookie")
  void loginUnknownIdentifierAndWrongPasswordReturnIdentical401() throws Exception {
    savePlayer("player2@example.com", "player_two", "StrongPass123!", PlayerStatus.ACTIVE);

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"nobody@example.com\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"player_two\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));
  }

  @Test
  @DisplayName("AC-LOG-3: 5 consecutive wrong passwords lock account for 15 minutes (423 Locked)")
  void loginFiveFailedAttemptsLocksAccount() throws Exception {
    savePlayer("lock@example.com", "lock_player", "StrongPass123!", PlayerStatus.ACTIVE);

    for (int i = 0; i < 5; i++) {
      resetRateLimits();
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"lock_player\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized());
    }

    resetRateLimits();
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"lock_player\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isLocked())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(jsonPath("$.errorCode").value("ACCOUNT_LOCKED"));
  }

  @Test
  @DisplayName(
      "AC-LOG-4 & ADR-005: Internally self-excluded player is blocked at login with 403"
          + " SELF_EXCLUDED and ClearCookie")
  void loginInternallySelfExcludedReturns403WithClearCookie() throws Exception {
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

    MvcResult result =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"se_player\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
            .andReturn();
    assertClearCookieAttributes(result.getResponse().getHeader(HttpHeaders.SET_COOKIE));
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

    MvcResult gamstopResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"gs_excluded\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"))
            .andReturn();
    assertClearCookieAttributes(gamstopResult.getResponse().getHeader(HttpHeaders.SET_COOKIE));

    Player updated = playerRepository.findById(player.getId()).orElseThrow();
    assertThat(updated.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);
    assertThat(complianceAuditLogRepository.findAll()).hasSize(1);
  }

  @Test
  @DisplayName("AC-LOG-6: GAMSTOP UNAVAILABLE fails closed with 503 COMPLIANCE_CHECK_UNAVAILABLE")
  void loginGamstopUnavailableReturns503() throws Exception {
    Player player =
        savePlayer(
            "gamstop-unavailable@example.com", "gs_unavail", "StrongPass123!", PlayerStatus.ACTIVE);

    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"gs_unavail\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("COMPLIANCE_CHECK_UNAVAILABLE"))
        .andExpect(jsonPath("$.accessToken").doesNotExist())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName(
      "AC-LOG-7 & ADR-005: Cookie-only refresh rotates token, replay revokes all sessions with"
          + " ClearCookie, and missing cookie returns 401 with ClearCookie")
  void refreshRotatesCookieDetectsReuseAndClearsCookieOnUnauthorized() throws Exception {
    savePlayer("rotate@example.com", "rotate_player", "StrongPass123!", PlayerStatus.ACTIVE);

    String r1 = loginAndExtractRefreshCookie("rotate_player", "StrongPass123!");

    // Missing cookie -> 401 with ClearCookie
    MvcResult missingResult =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web"))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("INVALID_REFRESH_TOKEN"))
            .andReturn();
    assertClearCookieAttributes(missingResult.getResponse().getHeader(HttpHeaders.SET_COOKIE));

    // Rotate R1 -> R2 (cookie-only, no request body)
    MvcResult refreshResult =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, r1)))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "20"))
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andReturn();
    String r2CookieHeader = refreshResult.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertRefreshCookieAttributes(r2CookieHeader);
    String r2 = extractCookieValue(r2CookieHeader);
    assertThat(r2).isNotEqualTo(r1);

    // Replay R1 -> 401 + ClearCookie and revokes R2 as well
    MvcResult reuseResult =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, r1)))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("INVALID_REFRESH_TOKEN"))
            .andReturn();
    assertClearCookieAttributes(reuseResult.getResponse().getHeader(HttpHeaders.SET_COOKIE));

    // R2 must now also be revoked
    MvcResult r2Result =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, r2)))
            .andExpect(status().isUnauthorized())
            .andReturn();
    assertClearCookieAttributes(r2Result.getResponse().getHeader(HttpHeaders.SET_COOKIE));
  }

  @Test
  @DisplayName(
      "AC-LOG-7, AC-LOG-8 & ADR-005: Duplicate __Secure-casino_rt cookies return 401 with NO"
          + " Set-Cookie and WITHOUT rotating or revoking any token")
  void duplicateRefreshCookiesReturn401WithNoSetCookieAndDoNotRotateOrRevoke() throws Exception {
    savePlayer("dup@example.com", "dup_player", "StrongPass123!", PlayerStatus.ACTIVE);
    String validToken = loginAndExtractRefreshCookie("dup_player", "StrongPass123!");

    // Duplicate cookies on /v1/auth/refresh -> 401, NO Set-Cookie, token untouched
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(
                    new Cookie(RefreshCookieSupport.COOKIE_NAME, validToken),
                    new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_forged_duplicate")))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("INVALID_REFRESH_TOKEN"));

    // Duplicate cookies on /v1/auth/logout -> 401, NO Set-Cookie, token untouched
    mockMvc
        .perform(
            post("/v1/auth/logout")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(
                    new Cookie(RefreshCookieSupport.COOKIE_NAME, validToken),
                    new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_forged_duplicate")))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("INVALID_REFRESH_TOKEN"));

    // Original valid token must still work (neither rotated nor revoked)
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, validToken)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());
  }

  @Test
  @DisplayName(
      "AC-LOG-4, AC-LOG-7 & ADR-005: Refresh is blocked with 403 SELF_EXCLUDED and ClearCookie"
          + " when active self-exclusion matches identity_hash under another account")
  void refreshBlockedByActiveIdentityHashSelfExclusionReturns403WithClearCookie() throws Exception {
    Player excludedHolder =
        savePlayer(
            "holder-refresh@example.com",
            "excluded_holder_refresh",
            "StrongPass123!",
            PlayerStatus.SELF_EXCLUDED);
    savePlayer("alias-refresh@example.com", "alias_refresh", "StrongPass123!", PlayerStatus.ACTIVE);

    String refreshToken = loginAndExtractRefreshCookie("alias_refresh", "StrongPass123!");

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

    MvcResult result =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, refreshToken)))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
            .andReturn();
    assertClearCookieAttributes(result.getResponse().getHeader(HttpHeaders.SET_COOKIE));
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

    String refreshToken = loginAndExtractRefreshCookie("active_alias_refresh", "StrongPass123!");

    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, refreshToken)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());
  }

  @Test
  @DisplayName(
      "AC-LOG-8 & ADR-005: Cookie-only logout requires no Bearer token, revokes only presented"
          + " token, returns 204 with ClearCookie, and is idempotent when missing or already"
          + " revoked")
  void logoutCookieOnlyRevokesOnlyPresentedTokenAndIsIdempotent() throws Exception {
    savePlayer("logout@example.com", "logout_player", "StrongPass123!", PlayerStatus.ACTIVE);

    String session1Token = loginAndExtractRefreshCookie("logout_player", "StrongPass123!");

    // Logout session 1 WITHOUT Authorization header (works even with missing/expired Bearer token)
    MvcResult logoutResult =
        mockMvc
            .perform(
                post("/v1/auth/logout")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, session1Token)))
            .andExpect(status().isNoContent())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "20"))
            .andReturn();
    assertClearCookieAttributes(logoutResult.getResponse().getHeader(HttpHeaders.SET_COOKIE));

    // Session 1 refresh must fail with 401
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, session1Token)))
        .andExpect(status().isUnauthorized());

    // Idempotent logout with already-revoked cookie -> 204 + ClearCookie
    MvcResult alreadyRevoked =
        mockMvc
            .perform(
                post("/v1/auth/logout")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, session1Token)))
            .andExpect(status().isNoContent())
            .andReturn();
    assertClearCookieAttributes(alreadyRevoked.getResponse().getHeader(HttpHeaders.SET_COOKIE));

    // Idempotent logout with missing cookie and expired Bearer header -> 204 + ClearCookie
    MvcResult missingCookie =
        mockMvc
            .perform(
                post("/v1/auth/logout")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer expired.jwt.token")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web"))
            .andExpect(status().isNoContent())
            .andReturn();
    assertClearCookieAttributes(missingCookie.getResponse().getHeader(HttpHeaders.SET_COOKIE));

    // Verify logout revokes ONLY the presented token (fresh second session stays valid)
    String freshA = loginAndExtractRefreshCookie("logout_player", "StrongPass123!");
    String freshB = loginAndExtractRefreshCookie("logout_player", "StrongPass123!");
    mockMvc
        .perform(
            post("/v1/auth/logout")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, freshA)))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, freshB)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());
  }

  @Test
  @DisplayName(
      "ADR-005: Check order (1) 429 rate limit -> (2) 403 exact Origin (no Referer fallback) ->"
          + " (3) 403 X-Casino-Client -> (4) 401 duplicate cookie; no Set-Cookie on 403/429")
  void checkOrderEnforcedOnRefreshAndLogout() throws Exception {
    // Step 2: Missing Origin with matching Referer -> 403, no Set-Cookie
    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.REFERER, ALLOWED_ORIGIN + "/lobby")
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web"))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("CSRF_ORIGIN_REJECTED"));

    // Step 2: Origin "null" and foreign origin -> 403, no Set-Cookie
    mockMvc
        .perform(
            post("/v1/auth/logout")
                .header(HttpHeaders.ORIGIN, "null")
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("CSRF_ORIGIN_REJECTED"));

    // Step 3: Valid Origin, missing/invalid X-Casino-Client -> 403, no Set-Cookie
    mockMvc
        .perform(
            post("/v1/auth/logout")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "invalid"))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("INVALID_CLIENT_HEADER"));

    // Step 1 precedes Step 2: exceed 20 req/min on /v1/auth/logout with NO Origin -> 21st is 429
    resetRateLimits();
    for (int i = 0; i < 20; i++) {
      mockMvc.perform(post("/v1/auth/logout")).andExpect(status().isForbidden());
    }
    mockMvc
        .perform(post("/v1/auth/logout"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "20"))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  @Test
  @DisplayName(
      "ADR-005: CORS allows exact configured origin with credentials and allowlisted headers, and"
          + " rejects foreign origins")
  void corsAllowsExactConfiguredOriginAndRejectsForeignOrigin() throws Exception {
    mockMvc
        .perform(
            options("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(
                    HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS,
                    "Authorization,Content-Type,Idempotency-Key,X-Correlation-Id,X-Casino-Client"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));

    mockMvc
        .perform(
            options("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, "https://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));

    // CR-3: Non-allowlisted header must be rejected on CORS preflight
    mockMvc
        .perform(
            options("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "X-Unexpected-Header"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
  }

  @Test
  @DisplayName(
      "SEC-1 & PD-1: Percent-encoded auth paths enforce shared canonical rate-limit buckets, CSRF"
          + " guards, and Cache-Control: no-store")
  void percentEncodedPathsEnforceCsrfRateLimitAndNoStore() throws Exception {
    // Encoded /v1/auth/%72efresh -> 403 CSRF_ORIGIN_REJECTED + no-store
    mockMvc
        .perform(post(URI.create("/v1/auth/%72efresh")))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ORIGIN))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(jsonPath("$.errorCode").value("CSRF_ORIGIN_REJECTED"));

    // Encoded /v1/auth/%6cogout with valid Origin but missing X-Casino-Client -> 403 + CORS headers
    mockMvc
        .perform(post(URI.create("/v1/auth/%6cogout")).header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ORIGIN))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
        .andExpect(jsonPath("$.errorCode").value("INVALID_CLIENT_HEADER"));

    // Encoded /v1/auth/%6cogin and /%761/auth/login share canonical /v1/auth/login bucket (limit 5)
    resetRateLimits();
    for (int i = 0; i < 3; i++) {
      mockMvc
          .perform(
              post(URI.create("/v1/auth/%6cogin"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"ghost_enc\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }
    for (int i = 0; i < 2; i++) {
      mockMvc
          .perform(
              post(URI.create("/%761/auth/login"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"ghost_enc\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }
    // 6th request via canonical path hits 429 with Vary: Origin and CORS headers for allowed origin
    mockMvc
        .perform(
            post("/v1/auth/login")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"ghost_enc\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ORIGIN))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  @Test
  @DisplayName(
      "SEC-6: Non-POST methods on /v1/auth/login require auth (401) and return 405 ProblemDetail"
          + " when authenticated")
  void unsupportedMethodOnAuthEndpointReturns401UnauthenticatedAnd405Authenticated()
      throws Exception {
    mockMvc
        .perform(get("/v1/auth/login"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    savePlayer("method@example.com", "method_player", "StrongPass123!", PlayerStatus.ACTIVE);
    MvcResult loginResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"identifier\":\"method_player\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String accessToken =
        new ObjectMapper()
            .readTree(loginResult.getResponse().getContentAsString())
            .get("accessToken")
            .asText();

    mockMvc
        .perform(get("/v1/auth/login").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
  }

  @Test
  @DisplayName(
      "SEC-3 & ADR-005: Logs never contain raw Cookie, Set-Cookie, Authorization, or refresh token"
          + " values on login, refresh, or logout (success and error paths)")
  void logsNeverContainSensitiveHeadersOrTokens() throws Exception {
    Logger rootLogger =
        (Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    rootLogger.addAppender(appender);
    try {
      savePlayer("redact@example.com", "redact_player", "StrongPass123!", PlayerStatus.ACTIVE);
      String secretBearer = "Bearer eyJ_super_secret_bearer_token_for_log_test";
      String bogusCookie = "rt_super_secret_bogus_cookie_value_for_log_test";

      // Login success
      String realRefreshToken = loginAndExtractRefreshCookie("redact_player", "StrongPass123!");

      // Refresh success
      MvcResult refreshed =
          mockMvc
              .perform(
                  post("/v1/auth/refresh")
                      .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                      .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                      .header(HttpHeaders.AUTHORIZATION, secretBearer)
                      .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, realRefreshToken)))
              .andExpect(status().isOk())
              .andReturn();
      String rotatedRefreshToken =
          extractCookieValue(refreshed.getResponse().getHeader(HttpHeaders.SET_COOKIE));

      // Refresh error (401 invalid token)
      mockMvc
          .perform(
              post("/v1/auth/refresh")
                  .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                  .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                  .header(HttpHeaders.AUTHORIZATION, secretBearer)
                  .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, bogusCookie)))
          .andExpect(status().isUnauthorized());

      // Logout success
      mockMvc
          .perform(
              post("/v1/auth/logout")
                  .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                  .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                  .header(HttpHeaders.AUTHORIZATION, secretBearer)
                  .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, rotatedRefreshToken)))
          .andExpect(status().isNoContent());

      String allLogs =
          appender.list.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .reduce("", (a, b) -> a + "\n" + b);
      assertThat(allLogs)
          .doesNotContain(realRefreshToken)
          .doesNotContain(rotatedRefreshToken)
          .doesNotContain(bogusCookie)
          .doesNotContain(secretBearer);
    } finally {
      rootLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  @DisplayName(
      "ADR-005: Error ProblemDetail bodies never echo Cookie, Set-Cookie, or Authorization values")
  void errorResponsesNeverLeakSensitiveHeadersOrTokens() throws Exception {
    String secretCookieToken = "rt_super_secret_token_value_999";
    String secretBearer = "Bearer eyJ_super_secret_jwt_payload";

    MvcResult forbidden =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, "https://evil.example")
                    .header(HttpHeaders.AUTHORIZATION, secretBearer)
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, secretCookieToken)))
            .andExpect(status().isForbidden())
            .andReturn();
    String forbiddenBody = forbidden.getResponse().getContentAsString();
    assertThat(forbiddenBody)
        .doesNotContain(secretCookieToken)
        .doesNotContain(secretBearer)
        .doesNotContain("https://evil.example");

    MvcResult unauthorized =
        mockMvc
            .perform(
                post("/v1/auth/refresh")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web")
                    .header(HttpHeaders.AUTHORIZATION, secretBearer)
                    .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, secretCookieToken)))
            .andExpect(status().isUnauthorized())
            .andReturn();
    String unauthorizedBody = unauthorized.getResponse().getContentAsString();
    assertThat(unauthorizedBody).doesNotContain(secretCookieToken).doesNotContain(secretBearer);
  }

  @Test
  @DisplayName(
      "AC-NFR-1: Exceeding 5 login requests per minute returns 429 with rate limit headers and"
          + " Cache-Control: no-store")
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
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  @Test
  @DisplayName(
      "AC-NFR-1: 6th login for one account is 429 with headers even from a new IP, while another"
          + " account from that same IP is not blocked")
  void loginPerAccountLimitIsIndependentOfIpAndOtherAccounts() throws Exception {
    savePlayer("limited@example.com", "limited_user", "StrongPass123!", PlayerStatus.ACTIVE);
    savePlayer("other@example.com", "other_user", "StrongPass123!", PlayerStatus.ACTIVE);

    for (int i = 1; i <= 5; i++) {
      int attempt = i;
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .with(request -> withRemoteAddr(request, "198.51.100." + attempt))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"limited_user\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized());
    }

    mockMvc
        .perform(
            post("/v1/auth/login")
                .with(request -> withRemoteAddr(request, "198.51.100.200"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"  LIMITED_User \",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(header().exists(RateLimitFilter.HEADER_RESET))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));

    mockMvc
        .perform(
            post("/v1/auth/login")
                .with(request -> withRemoteAddr(request, "198.51.100.200"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"other_user\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "3"));
  }

  @Test
  @DisplayName(
      "SEC-1: valid login JSON padded beyond 4 KiB is still subject to the per-account limit")
  void paddedLoginBodyIsStillSubjectToPerAccountLimit() throws Exception {
    savePlayer("padded@example.com", "padded_user", "StrongPass123!", PlayerStatus.ACTIVE);
    String padding = " ".repeat(8192);
    String paddedBody =
        "{\"identifier\":\"padded_user\"," + padding + "\"password\":\"WrongPass123!\"}";

    for (int i = 1; i <= 5; i++) {
      int attempt = i;
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .with(request -> withRemoteAddr(request, "203.0.113." + attempt))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(paddedBody))
          .andExpect(status().isUnauthorized());
    }

    mockMvc
        .perform(
            post("/v1/auth/login")
                .with(request -> withRemoteAddr(request, "203.0.113.200"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(paddedBody))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  @Test
  @DisplayName("AC-NFR-1: an IP-rejected login never consumes the per-account budget")
  void ipRejectedLoginDoesNotConsumeAccountBudget() throws Exception {
    savePlayer("budget@example.com", "budget_user", "StrongPass123!", PlayerStatus.ACTIVE);

    for (int i = 0; i < 5; i++) {
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .with(request -> withRemoteAddr(request, "192.0.2.1"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"noise_user\",\"password\":\"WrongPass123!\"}"))
          .andExpect(status().isUnauthorized());
    }
    for (int i = 0; i < 3; i++) {
      mockMvc
          .perform(
              post("/v1/auth/login")
                  .with(request -> withRemoteAddr(request, "192.0.2.1"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"identifier\":\"budget_user\",\"password\":\"StrongPass123!\"}"))
          .andExpect(status().isTooManyRequests());
    }

    mockMvc
        .perform(
            post("/v1/auth/login")
                .with(request -> withRemoteAddr(request, "192.0.2.50"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"budget_user\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "4"));
  }

  private static org.springframework.mock.web.MockHttpServletRequest withRemoteAddr(
      org.springframework.mock.web.MockHttpServletRequest request, String remoteAddr) {
    request.setRemoteAddr(remoteAddr);
    return request;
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
        .andExpect(jsonPath("$.paths['/v1/auth/logout'].post.operationId").value("logoutPlayer"))
        .andExpect(jsonPath("$.components.securitySchemes.refreshCookie.in").value("cookie"))
        .andExpect(
            jsonPath("$.components.securitySchemes.refreshCookie.name")
                .value(RefreshCookieSupport.COOKIE_NAME));
  }

  private String loginAndExtractRefreshCookie(String identifier, String password) throws Exception {
    MvcResult loginResult =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"identifier\":\""
                            + identifier
                            + "\",\"password\":\""
                            + password
                            + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String setCookie = loginResult.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertRefreshCookieAttributes(setCookie);
    return extractCookieValue(setCookie);
  }

  private static void assertRefreshCookieAttributes(
      @org.jspecify.annotations.Nullable String setCookie) {
    assertThat(setCookie)
        .isNotNull()
        .startsWith(RefreshCookieSupport.COOKIE_NAME + "=")
        .contains("Path=/v1/auth")
        .contains("Max-Age=604800")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
  }

  private static void assertClearCookieAttributes(
      @org.jspecify.annotations.Nullable String setCookie) {
    assertThat(setCookie)
        .isNotNull()
        .startsWith(RefreshCookieSupport.COOKIE_NAME + "=;")
        .contains("Path=/v1/auth")
        .contains("Max-Age=0")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
  }

  private static String extractCookieValue(@org.jspecify.annotations.Nullable String setCookie) {
    String nonNull = java.util.Objects.requireNonNull(setCookie, "Set-Cookie header must be set");
    String prefix = RefreshCookieSupport.COOKIE_NAME + "=";
    int start = nonNull.indexOf(prefix) + prefix.length();
    int end = nonNull.indexOf(';', start);
    return end > start ? nonNull.substring(start, end) : nonNull.substring(start);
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

  @TestConfiguration
  static class FixedClockConfig {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(Instant.parse("2026-12-11T10:20:00Z"), java.time.ZoneOffset.UTC);
    }
  }
}
