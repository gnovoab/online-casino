package com.gnovoab.casino.player;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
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

/**
 * Security L3 contract (board #73): every backend self-exclusion / GAMSTOP {@code 403} response
 * MUST carry the exact machine-readable {@code errorCode} ({@code SELF_EXCLUDED} / {@code
 * GAMSTOP_EXCLUDED}) — frontend session-wipe logic keys on it, and an unknown code means no wipe.
 * This class pins the full API-reachable emission matrix in one place:
 *
 * <ul>
 *   <li>login internal self-exclusion → {@code SELF_EXCLUDED} (AuthService)
 *   <li>login GAMSTOP excluded → {@code GAMSTOP_EXCLUDED} (AuthService)
 *   <li>registration GAMSTOP excluded → {@code GAMSTOP_EXCLUDED} (RegistrationService)
 *   <li>registration anti-circumvention (identity_hash) → {@code SELF_EXCLUDED}
 *       (RegistrationService; AC-SE-4)
 *   <li>refresh while excluded → {@code SELF_EXCLUDED} (AuthService rotation path)
 *   <li>JwtAuthenticationFilter guard on protected routes (wallet, profile) → {@code SELF_EXCLUDED}
 *   <li>re-activating an already-excluded player → {@code SELF_EXCLUDED} (guard-emitted at the API;
 *       the service-level site is unit-pinned in SelfExclusionServiceTest)
 * </ul>
 *
 * Race-only service re-checks that the guard normally pre-empts (WalletService,
 * PlayerProfileService) emit through the same {@code CasinoException} path and are unit-pinned with
 * exact-code assertions in their service tests; they are not deterministically reachable over HTTP
 * without a concurrent status flip mid-request. All prod sites were audited for this contract:
 * every site already emits the exact code, so this slice is test-only.
 */
@SpringBootTest(properties = {"casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Exclusion 403 errorCode Contract Tests (Security L3, board #73)")
class ExclusionErrorCodeContractIntegrationTest {

  private static final String DEV_ORIGIN = "http://localhost:5173";
  private static final String PASSWORD = "StrongPass123!";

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
  @DisplayName("Login blocked by internal self-exclusion carries errorCode SELF_EXCLUDED")
  void loginInternalSelfExcludedCarriesSelfExcludedCode() throws Exception {
    Player player =
        savePlayer(
            "contract-login-se@example.com", "contract_login_se", PlayerStatus.SELF_EXCLUDED);
    saveExclusion(player, null);

    mockMvc
        .perform(loginRequest("contract_login_se", PASSWORD))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(jsonPath("$.accessToken").doesNotExist())
        .andExpect(content().string(not(containsString(PASSWORD))));
  }

  @Test
  @DisplayName("Login blocked by GAMSTOP carries errorCode GAMSTOP_EXCLUDED")
  void loginGamstopExcludedCarriesGamstopCode() throws Exception {
    savePlayer("gamstop-excluded-contract@example.com", "contract_login_gs", PlayerStatus.ACTIVE);

    mockMvc
        .perform(loginRequest("contract_login_gs", PASSWORD))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"))
        .andExpect(jsonPath("$.accessToken").doesNotExist())
        .andExpect(content().string(not(containsString(PASSWORD))));
  }

  @Test
  @DisplayName("Registration blocked by GAMSTOP carries errorCode GAMSTOP_EXCLUDED")
  void registerGamstopExcludedCarriesGamstopCode() throws Exception {
    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Gina",
                        "Blocked",
                        "1990-01-01",
                        "SW1A 2AA",
                        "gamstop-excluded-contract-reg@example.com",
                        "contract_reg_gs",
                        PASSWORD)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"))
        .andExpect(content().string(not(containsString(PASSWORD))));
  }

  @Test
  @DisplayName(
      "Registration anti-circumvention (identity_hash) carries errorCode SELF_EXCLUDED (AC-SE-4)")
  void registerAntiCircumventionCarriesSelfExcludedCode() throws Exception {
    Player holder =
        savePlayer("contract-holder@example.com", "contract_holder", PlayerStatus.SELF_EXCLUDED);
    Instant now = clock.instant();
    String idHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            holder.getId(),
            "contract-holder@example.com",
            idHash,
            "PERMANENT",
            now.minusSeconds(300),
            null,
            true,
            now.minusSeconds(300)));

    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Jane",
                        "Doe",
                        "1992-05-14",
                        "SW1A 2AA",
                        "contract-new-alias@example.com",
                        "contract_new_alias",
                        PASSWORD)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(content().string(not(containsString(PASSWORD))));
  }

  @Test
  @DisplayName("Refresh while excluded carries errorCode SELF_EXCLUDED and ClearCookie")
  void refreshWhileExcludedCarriesSelfExcludedCode() throws Exception {
    Player player =
        savePlayer("contract-refresh@example.com", "contract_refresh", PlayerStatus.ACTIVE);
    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("contract_refresh", PASSWORD));

    Player persisted = playerRepository.findById(player.getId()).orElseThrow();
    persisted.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.save(persisted);

    mockMvc
        .perform(
            post("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, DEV_ORIGIN)
                .header(
                    CookieAuthCsrfFilter.CLIENT_HEADER_NAME,
                    CookieAuthCsrfFilter.EXPECTED_CLIENT_VALUE)
                .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, session.refreshToken())))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
        .andExpect(jsonPath("$.accessToken").doesNotExist());
  }

  @Test
  @DisplayName("Guard on GET /v1/wallets/me carries errorCode SELF_EXCLUDED and leaks no balance")
  void guardOnWalletRouteCarriesSelfExcludedCode() throws Exception {
    String accessToken = loginThenFlipToSelfExcluded();

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
        .andExpect(content().string(not(containsString("balance"))))
        .andExpect(jsonPath("$.balance").doesNotExist());
  }

  @Test
  @DisplayName("Guard on GET /v1/players/me carries errorCode SELF_EXCLUDED and leaks no PII")
  void guardOnProfileRouteCarriesSelfExcludedCode() throws Exception {
    String accessToken = loginThenFlipToSelfExcluded();

    mockMvc
        .perform(get("/v1/players/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
        .andExpect(content().string(not(containsString("contract-guard@example.com"))))
        .andExpect(jsonPath("$.email").doesNotExist());
  }

  @Test
  @DisplayName("Re-activating an already self-excluded player carries errorCode SELF_EXCLUDED")
  void activateWhenAlreadyExcludedCarriesSelfExcludedCode() throws Exception {
    savePlayer("contract-activate@example.com", "contract_activate", PlayerStatus.ACTIVE);
    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("contract_activate", PASSWORD));
    String accessToken = session.tokenResponse().accessToken();

    // First activation succeeds; the player is now SELF_EXCLUDED.
    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isCreated());

    // Second activation attempt with the stale JWT: the guard rejects with the exact code the
    // frontend wipe keys on (the service-level already-excluded site is unit-pinned).
    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(content().string(not(containsString(PASSWORD))));
  }

  private String loginThenFlipToSelfExcluded() {
    Player player = savePlayer("contract-guard@example.com", "contract_guard", PlayerStatus.ACTIVE);
    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("contract_guard", PASSWORD));
    Player persisted = playerRepository.findById(player.getId()).orElseThrow();
    persisted.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.save(persisted);
    return session.tokenResponse().accessToken();
  }

  private Player savePlayer(String email, String username, PlayerStatus status) {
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
            Objects.requireNonNull(passwordEncoder.encode(PASSWORD)),
            status,
            clock.instant()));
  }

  private void saveExclusion(Player player, @org.jspecify.annotations.Nullable Instant expiresAt) {
    Instant now = clock.instant();
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            player.getId(),
            player.getEmail(),
            "dummy-hash",
            expiresAt == null ? "PERMANENT" : "SIX_MONTHS",
            now.minusSeconds(300),
            expiresAt,
            true,
            now.minusSeconds(300)));
  }

  private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
      loginRequest(String identifier, String password) {
    return post("/v1/auth/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"identifier\":\"" + identifier + "\",\"password\":\"" + password + "\"}");
  }

  private static String registrationJson(
      String firstName,
      String lastName,
      String dob,
      String postcode,
      String email,
      String username,
      String password) {
    return """
    {
      "firstName": "%s",
      "lastName": "%s",
      "dateOfBirth": "%s",
      "addressLine1": "10 Downing Street",
      "city": "London",
      "postcode": "%s",
      "country": "GB",
      "email": "%s",
      "username": "%s",
      "password": "%s"
    }
    """
        .formatted(firstName, lastName, dob, postcode, email, username, password);
  }
}
