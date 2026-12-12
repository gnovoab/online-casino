package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.ComplianceAuditLog;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import com.gnovoab.casino.wallet.service.WalletProvisioningPort;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.IllegalTransactionStateException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Player Registration Integration Tests (AC-REG-1 through AC-REG-9, AC-SE-4, AC-NFR-1)")
class RegistrationIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  private final ObjectMapper objectMapper = new ObjectMapper();
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private WalletProvisioningPort walletProvisioningPort;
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
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-REG-1: Registers 18+ player, provisions 0.00 PLAY wallet, audits GAMSTOP, and allows"
          + " login")
  void registerValidPlayerProvisionsWalletAndAllowsLogin() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/v1/auth/register")
                    .header(CorrelationIdFilter.HEADER_NAME, "corr-reg-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        registrationJson(
                            "Jane",
                            "Doe",
                            "1992-05-14",
                            "SW1A 2AA",
                            "Player1@Example.com",
                            "lucky_player",
                            "StrongPass123!")))
            .andExpect(status().isCreated())
            .andExpect(header().exists(RateLimitFilter.HEADER_LIMIT))
            .andExpect(header().exists(RateLimitFilter.HEADER_REMAINING))
            .andExpect(header().exists(RateLimitFilter.HEADER_RESET))
            .andExpect(jsonPath("$.playerId").isNotEmpty())
            .andExpect(jsonPath("$.email").value("player1@example.com"))
            .andExpect(jsonPath("$.username").value("lucky_player"))
            .andExpect(jsonPath("$.firstName").value("Jane"))
            .andExpect(jsonPath("$.lastName").value("Doe"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.createdAt").isNotEmpty())
            .andReturn();

    // Security: response must never echo password, DOB, address, or postcode
    JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(json.has("password")).isFalse();
    assertThat(json.has("passwordHash")).isFalse();
    assertThat(json.has("dateOfBirth")).isFalse();
    assertThat(json.has("addressLine1")).isFalse();
    assertThat(json.has("postcode")).isFalse();

    UUID playerId = UUID.fromString(json.get("playerId").asText());
    Wallet wallet = walletRepository.findByPlayerId(playerId).orElseThrow();
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("0.00"));
    assertThat(wallet.getCurrency()).isEqualTo(Wallet.CURRENCY_PLAY);
    assertThat(wallet.getVersion()).isZero();

    List<ComplianceAuditLog> audits = complianceAuditLogRepository.findAll();
    assertThat(audits).hasSize(1);
    assertThat(audits.getFirst().getCorrelationId()).isEqualTo("corr-reg-1");
    assertThat(audits.getFirst().getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
    assertThat(audits.getFirst().getOutcome()).isEqualTo(ComplianceOutcome.NOT_EXCLUDED);
    assertThat(audits.getFirst().getPlayerId()).isEqualTo(playerId);

    // End-to-end: registered player can immediately log in
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"lucky_player\",\"password\":\"StrongPass123!\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());
  }

  @Test
  @DisplayName("AC-REG-2: Accepts applicant whose 18th birthday is exactly today (UTC)")
  void registerExactEighteenthBirthdayReturns201() throws Exception {
    LocalDate exact18Dob = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusYears(18);

    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Alex",
                        "Eighteen",
                        exact18Dob.toString(),
                        "E1 6AN",
                        "exact18@example.com",
                        "exact_18",
                        "StrongPass123!")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("ACTIVE"));
  }

  @Test
  @DisplayName("AC-REG-3: Rejects applicant aged 17y 364d with 422 UNDERAGE_APPLICANT")
  void registerUnderageApplicantReturns422AndCreatesNothing() throws Exception {
    LocalDate underageDob =
        LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusYears(18).plusDays(1);

    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Young",
                        "User",
                        underageDob.toString(),
                        "SW1A 2AA",
                        "young@example.com",
                        "young_user",
                        "StrongPass123!")))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.errorCode").value("UNDERAGE_APPLICANT"));

    assertThat(playerRepository.count()).isZero();
    assertThat(walletRepository.count()).isZero();
    assertThat(complianceAuditLogRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "AC-REG-4: Rejects duplicate email and duplicate username (case-insensitive) with 409")
  void registerDuplicateEmailOrUsernameReturns409() throws Exception {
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
                        "unique@example.com",
                        "Unique_User",
                        "StrongPass123!")))
        .andExpect(status().isCreated());

    // Duplicate email (different case)
    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Other",
                        "Person",
                        "1990-01-01",
                        "EC1A 1BB",
                        "UNIQUE@EXAMPLE.COM",
                        "other_user",
                        "StrongPass123!")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("PLAYER_ALREADY_EXISTS"));

    // Duplicate username (different case)
    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Other",
                        "Person",
                        "1990-01-01",
                        "EC1A 1BB",
                        "second@example.com",
                        "unique_user",
                        "StrongPass123!")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("PLAYER_ALREADY_EXISTS"));

    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "AC-REG-5 & AC-SE-4: Blocks internally self-excluded applicant by email or identity hash")
  void registerInternallySelfExcludedByEmailOrIdentityHashReturns403() throws Exception {
    Instant now = clock.instant();
    Player excludedPlayer =
        playerRepository.save(
            new Player(
                UUID.randomUUID(),
                "Sam",
                "Excluded",
                LocalDate.of(1988, 3, 20),
                "1 High Street",
                "Manchester",
                "M1 1AE",
                "GB",
                "sam-se@example.com",
                "sam_excluded",
                java.util.Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
                PlayerStatus.SELF_EXCLUDED,
                now.minusSeconds(3600)));

    String idHash =
        identityHashService.computeHash("Sam", "Excluded", LocalDate.of(1988, 3, 20), "M1 1AE");
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            excludedPlayer.getId(),
            "sam-se@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(300),
            now.plusSeconds(86_400),
            true,
            now.minusSeconds(300)));

    // AC-SE-4: Attempt circumvention with brand-new email/username but same identity (varying
    // case/whitespace)
    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        " sam ",
                        "EXCLUDED",
                        "1988-03-20",
                        "m11ae",
                        "circumvent@example.com",
                        "new_alias",
                        "StrongPass123!")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isZero();
    assertThat(complianceAuditLogRepository.findAll())
        .hasSize(1)
        .first()
        .satisfies(log -> {
          assertThat(log.getCheckType()).isEqualTo(ComplianceCheckType.INTERNAL_SELF_EXCLUSION);
          assertThat(log.getOutcome()).isEqualTo(ComplianceOutcome.EXCLUDED);
          assertThat(log.getPlayerId()).isNull();
        });
  }

  @Test
  @DisplayName("AC-REG-5: Permanent self-exclusion (expiresAt = null) blocks registration with 403")
  void registerPermanentSelfExclusionReturns403() throws Exception {
    Instant now = clock.instant();
    Player excludedPlayer =
        playerRepository.save(
            new Player(
                UUID.randomUUID(),
                "Pat",
                "Permanent",
                LocalDate.of(1985, 7, 10),
                "5 Park Lane",
                "London",
                "W1K 1BE",
                "GB",
                "perm-se@example.com",
                "perm_excluded",
                java.util.Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
                PlayerStatus.SELF_EXCLUDED,
                now.minusSeconds(3600)));

    String idHash =
        identityHashService.computeHash("Pat", "Permanent", LocalDate.of(1985, 7, 10), "W1K 1BE");
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            excludedPlayer.getId(),
            "perm-se@example.com",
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
                        "Pat",
                        "Permanent",
                        "1985-07-10",
                        "W1K 1BE",
                        "perm-retry@example.com",
                        "perm_retry",
                        "StrongPass123!")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isZero();
  }

  @Test
  @DisplayName("AC-REG-5: Expired self-exclusion (expiresAt <= now) allows registration with 201")
  void registerExpiredSelfExclusionReturns201() throws Exception {
    Instant now = clock.instant();
    Player formerExcluded =
        playerRepository.save(
            new Player(
                UUID.randomUUID(),
                "Erin",
                "Expired",
                LocalDate.of(1991, 4, 2),
                "9 Baker Street",
                "London",
                "NW1 6XE",
                "GB",
                "erin-old@example.com",
                "erin_old",
                java.util.Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
                PlayerStatus.ACTIVE,
                now.minusSeconds(86_400)));

    String idHash =
        identityHashService.computeHash("Erin", "Expired", LocalDate.of(1991, 4, 2), "NW1 6XE");
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            formerExcluded.getId(),
            "erin-old@example.com",
            idHash,
            "SIX_MONTHS",
            now.minusSeconds(86_400),
            now.minusSeconds(60),
            true,
            now.minusSeconds(86_400)));

    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Erin",
                        "Expired",
                        "1991-04-02",
                        "NW1 6XE",
                        "erin-new@example.com",
                        "erin_new",
                        "StrongPass123!")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("ACTIVE"));

    assertThat(playerRepository.count()).isEqualTo(2);
    assertThat(walletRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "AC-REG-6: GAMSTOP EXCLUDED blocks registration with 403 and creates no player/wallet")
  void registerGamstopExcludedReturns403() throws Exception {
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
                        "gamstop-excluded-reg@example.com",
                        "gs_excl_reg",
                        "StrongPass123!")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"));

    assertThat(playerRepository.count()).isZero();
    assertThat(walletRepository.count()).isZero();
    assertThat(complianceAuditLogRepository.findAll())
        .hasSize(1)
        .first()
        .satisfies(log -> {
          assertThat(log.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
          assertThat(log.getOutcome()).isEqualTo(ComplianceOutcome.EXCLUDED);
        });
  }

  @Test
  @DisplayName("AC-REG-7: GAMSTOP PREVIOUSLY_EXCLUDED allows registration and audits it")
  void registerGamstopPreviouslyExcludedReturns201AndAudits() throws Exception {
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
                        "gamstop-previous-reg@example.com",
                        "gs_prev_reg",
                        "StrongPass123!")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("ACTIVE"));

    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isEqualTo(1);
    assertThat(complianceAuditLogRepository.findAll())
        .hasSize(1)
        .first()
        .satisfies(log -> {
          assertThat(log.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
          assertThat(log.getOutcome()).isEqualTo(ComplianceOutcome.PREVIOUSLY_EXCLUDED);
          assertThat(log.getPlayerId()).isNotNull();
        });
  }

  @Test
  @DisplayName("AC-REG-8: GAMSTOP UNAVAILABLE fails closed with 503 and creates no player/wallet")
  void registerGamstopUnavailableReturns503() throws Exception {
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
                        "gamstop-unavailable-reg@example.com",
                        "gs_unavail_reg",
                        "StrongPass123!")))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("COMPLIANCE_CHECK_UNAVAILABLE"));

    assertThat(playerRepository.count()).isZero();
    assertThat(walletRepository.count()).isZero();
    assertThat(complianceAuditLogRepository.findAll())
        .hasSize(1)
        .first()
        .satisfies(log -> {
          assertThat(log.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
          assertThat(log.getOutcome()).isEqualTo(ComplianceOutcome.UNAVAILABLE);
        });
  }

  @Test
  @DisplayName("AC-REG-9: Invalid input returns 400 VALIDATION_ERROR with fieldErrors")
  void registerInvalidInputReturns400WithFieldErrors() throws Exception {
    String invalidPayload =
        """
        {
          "firstName": "",
          "lastName": "Doe",
          "dateOfBirth": null,
          "addressLine1": "10 Downing Street",
          "city": "London",
          "postcode": " ",
          "country": "UK1",
          "email": "not-an-email",
          "username": "ab",
          "password": "short"
        }
        """;

    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(invalidPayload))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors").isArray())
        .andExpect(jsonPath("$.fieldErrors.length()").value(org.hamcrest.Matchers.greaterThan(4)));
  }

  @Test
  @DisplayName("AC-REG-9: Whitespace-padded postcode with trimmed length < 2 returns 400")
  void registerWhitespacePaddedShortPostcodeReturns400() throws Exception {
    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Jane",
                        "Doe",
                        "1992-05-14",
                        " A ",
                        "short-pc@example.com",
                        "short_pc",
                        "StrongPass123!")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors[0].field").value("postcode"));
  }

  @Test
  @DisplayName(
      "AC-NFR-1: Exceeding 5 registration requests per minute returns 429 with rate limit headers")
  void registerExceedingRateLimitReturns429() throws Exception {
    LocalDate underageDob =
        LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusYears(18).plusDays(1);

    for (int i = 0; i < 5; i++) {
      mockMvc
          .perform(
              post("/v1/auth/register")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      registrationJson(
                          "Rate",
                          "Limit",
                          underageDob.toString(),
                          "SW1A 2AA",
                          "rl" + i + "@example.com",
                          "rl_user_" + i,
                          "StrongPass123!")))
          .andExpect(status().isUnprocessableContent());
    }

    mockMvc
        .perform(
            post("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registrationJson(
                        "Rate",
                        "Limit",
                        underageDob.toString(),
                        "SW1A 2AA",
                        "rl5@example.com",
                        "rl_user_5",
                        "StrongPass123!")))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(RateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  @Test
  @DisplayName("OpenAPI 3.1 spec documents POST /v1/auth/register with operationId registerPlayer")
  void openApiDocsIncludeRegisterEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.paths['/v1/auth/register'].post.operationId").value("registerPlayer"));
  }

  @Test
  @DisplayName("L-2: WalletProvisioningPort requires an active transaction (Propagation.MANDATORY)")
  void provisionWalletOutsideTransactionThrowsIllegalTransactionState() {
    assertThatThrownBy(() -> walletProvisioningPort.provisionWallet(UUID.randomUUID()))
        .isInstanceOf(IllegalTransactionStateException.class);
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
