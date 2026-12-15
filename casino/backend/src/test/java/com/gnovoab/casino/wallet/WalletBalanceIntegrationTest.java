package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import com.gnovoab.casino.wallet.service.WalletService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
@DisplayName("Wallet Balance Integration Tests (AC-3.1, AC-WAL-8, board #22)")
class WalletBalanceIntegrationTest {

  private static final Instant UPDATED_AT = Instant.parse("2026-12-11T10:20:00Z");

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private final ObjectMapper objectMapper = new ObjectMapper();

  // Parses JSON numbers as BigDecimal so scale assertions observe the exact wire scale.
  private final ObjectMapper bigDecimalObjectMapper =
      new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private JwtService jwtService;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-3.1: ACTIVE player receives 200 with exactly the WalletResponse contract fields,"
          + " scale-2 balance, PLAY currency, and updatedAt")
  void activePlayerReceivesExactWalletContract() throws Exception {
    Player player = savePlayer("bal@example.com", "bal_user", PlayerStatus.ACTIVE);
    Wallet wallet = saveWallet(player.getId(), new BigDecimal("250.00"));
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    MvcResult result =
        mockMvc
            .perform(
                get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.walletId").value(wallet.getId().toString()))
            .andExpect(jsonPath("$.playerId").value(player.getId().toString()))
            .andExpect(jsonPath("$.currency").value("PLAY"))
            .andExpect(jsonPath("$.updatedAt").value("2026-12-11T10:20:00Z"))
            .andReturn();

    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    List<String> fieldNames = new ArrayList<>();
    body.fieldNames().forEachRemaining(fieldNames::add);
    assertThat(fieldNames)
        .containsExactlyInAnyOrder("walletId", "playerId", "balance", "currency", "updatedAt");

    // NUMERIC(19,2) serialization: exact scale-2 rendering in the raw JSON body.
    assertThat(result.getResponse().getContentAsString()).contains("\"balance\":250.00");
    JsonNode decimalBody =
        bigDecimalObjectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(decimalBody.get("balance").decimalValue())
        .isEqualByComparingTo(new BigDecimal("250.00"));
  }

  @Test
  @DisplayName("AC-3.1: newly registered player's zero balance serializes as 0.00 with scale 2")
  void zeroBalanceSerializesWithScaleTwo() throws Exception {
    Player player = savePlayer("zero@example.com", "zero_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE);
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    MvcResult result =
        mockMvc
            .perform(
                get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
            .andExpect(status().isOk())
            .andReturn();

    assertThat(result.getResponse().getContentAsString()).contains("\"balance\":0.00");
    JsonNode body = bigDecimalObjectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(body.get("balance").decimalValue()).isEqualByComparingTo(new BigDecimal("0.00"));
  }

  @Test
  @DisplayName(
      "BR-WAL-4: playerId comes strictly from the JWT sub; a foreign playerId query"
          + " parameter is ignored and the caller only ever sees their own wallet")
  void principalOnlyOwnershipIgnoresClientSuppliedPlayerId() throws Exception {
    Player owner = savePlayer("owner@example.com", "owner_user", PlayerStatus.ACTIVE);
    Player other = savePlayer("other@example.com", "other_user", PlayerStatus.ACTIVE);
    Wallet ownerWallet = saveWallet(owner.getId(), new BigDecimal("111.11"));
    saveWallet(other.getId(), new BigDecimal("222.22"));
    String ownerToken = jwtService.issueAccessToken(owner.getId(), owner.getUsername());

    mockMvc
        .perform(
            get("/v1/wallets/me")
                .queryParam("playerId", other.getId().toString())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.walletId").value(ownerWallet.getId().toString()))
        .andExpect(jsonPath("$.playerId").value(owner.getId().toString()))
        .andExpect(jsonPath("$.balance").value(111.11));
  }

  @Test
  @DisplayName("Unauthenticated request receives canonical 401 UNAUTHORIZED")
  void unauthenticatedRequestReceives401() throws Exception {
    mockMvc
        .perform(get("/v1/wallets/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://casino.gnovoab.com/errors/unauthorized"))
        .andExpect(jsonPath("$.title").value("Unauthorized"))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(
            jsonPath("$.detail").value("Missing, invalid, or expired authentication credentials."))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
        .andExpect(jsonPath("$.balance").doesNotExist());
  }

  @Test
  @DisplayName("Invalid Bearer token receives canonical 401 UNAUTHORIZED")
  void invalidTokenReceives401() throws Exception {
    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName(
      "AC-WAL-8: SELF_EXCLUDED player receives 403 SELF_EXCLUDED with ClearCookie and"
          + " no balance data")
  void selfExcludedPlayerReceives403() throws Exception {
    Player excluded =
        savePlayer("excluded-bal@example.com", "excl_bal", PlayerStatus.SELF_EXCLUDED);
    saveWallet(excluded.getId(), new BigDecimal("500.00"));
    String accessToken = jwtService.issueAccessToken(excluded.getId(), excluded.getUsername());

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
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
        .andExpect(jsonPath("$.balance").doesNotExist())
        .andExpect(jsonPath("$.walletId").doesNotExist());
  }

  @Test
  @DisplayName("Same JWT: ACTIVE reads balance, live flip to SELF_EXCLUDED blocks with 403")
  void activeToSelfExcludedLiveTransitionBlocksBalance() throws Exception {
    Player player = savePlayer("flip-bal@example.com", "flip_bal", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("75.50"));
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balance").value(75.50));

    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(player);

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(jsonPath("$.balance").doesNotExist());
  }

  @Test
  @DisplayName(
      "ACTIVE player without a wallet row receives generic 500 INTERNAL_ERROR"
          + " (invariant violation, CR-2) and no wallet is created by the read")
  void missingWalletReceives500AndIsNotCreated() throws Exception {
    Player player = savePlayer("nowallet@example.com", "nowallet_user", PlayerStatus.ACTIVE);
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isInternalServerError())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://casino.gnovoab.com/errors/internal-error"))
        .andExpect(jsonPath("$.title").value("Internal Server Error"))
        .andExpect(jsonPath("$.status").value(500))
        .andExpect(jsonPath("$.detail").value("An unexpected error occurred."))
        .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.balance").doesNotExist())
        .andExpect(content().string(not(containsString(player.getId().toString()))));

    assertThat(walletRepository.count()).isZero();

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isInternalServerError());
    assertThat(walletRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "PD-1: missing-wallet invariant violation logs playerId server-side at ERROR while the"
          + " 500 response body carries neither playerId nor balance")
  void missingWalletLogsPlayerIdServerSideWithoutLeakingItToResponse() throws Exception {
    Player player = savePlayer("pd1@example.com", "pd1_user", PlayerStatus.ACTIVE);
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(root.getLoggerContext());
    appender.start();
    root.addAppender(appender);
    MvcResult result;
    try {
      result =
          mockMvc
              .perform(
                  get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
              .andExpect(status().isInternalServerError())
              .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
              .andReturn();
    } finally {
      root.detachAppender(appender);
      appender.stop();
    }

    assertThat(appender.list)
        .anySatisfy(event -> {
          assertThat(event.getLoggerName()).isEqualTo(WalletService.class.getName());
          assertThat(event.getLevel()).isEqualTo(Level.ERROR);
          assertThat(event.getFormattedMessage())
              .contains("Wallet invariant violated: ACTIVE player has no wallet row: playerId=")
              .contains(player.getId().toString());
        });
    assertThat(result.getResponse().getContentAsString())
        .doesNotContain(player.getId().toString())
        .doesNotContain("\"balance\"");
  }

  @Test
  @DisplayName("Valid JWT for a missing player fails closed with 401 UNAUTHORIZED")
  void missingPlayerReceives401() throws Exception {
    String accessToken = jwtService.issueAccessToken(UUID.randomUUID(), "ghost_bal");

    mockMvc
        .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
        .andExpect(jsonPath("$.balance").doesNotExist());
  }

  @Test
  @DisplayName(
      "OpenAPI /v3/api-docs documents GET /v1/wallets/me as getMyWallet with pinned 500"
          + " response and YAML-matching balance/currency schema")
  void openApiDocsIncludeWalletEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/v1/wallets/me'].get.operationId").value("getMyWallet"))
        .andExpect(jsonPath("$.paths['/v1/wallets/me'].get.responses['500']").exists())
        .andExpect(jsonPath("$.components.schemas.WalletResponse").exists())
        .andExpect(jsonPath("$.components.schemas.WalletResponse.properties.balance").exists())
        .andExpect(
            jsonPath("$.components.schemas.WalletResponse.properties.balance.type").value("number"))
        .andExpect(
            jsonPath("$.components.schemas.WalletResponse.properties.balance.format")
                .value("decimal"))
        .andExpect(
            jsonPath("$.components.schemas.WalletResponse.properties.currency.enum[0]")
                .value("PLAY"))
        .andExpect(jsonPath("$.components.schemas.WalletResponse.properties.length()").value(5));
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

  private Wallet saveWallet(UUID playerId, BigDecimal balance) {
    return walletRepository.saveAndFlush(
        new Wallet(UUID.randomUUID(), playerId, balance, Wallet.CURRENCY_PLAY, UPDATED_AT));
  }
}
