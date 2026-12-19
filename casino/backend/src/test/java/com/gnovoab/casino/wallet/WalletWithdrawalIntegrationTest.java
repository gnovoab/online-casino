package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import com.gnovoab.casino.CasinoApplication;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// CASINO_LOCK_TIMEOUT_MS=500 keeps the lock-timeout rollback test fast; MutableClock drives the
// 24h idempotency expiry boundary deterministically.
@SpringBootTest(
    classes = CasinoApplication.class,
    properties = {"CASINO_LOCK_TIMEOUT_MS=500", "casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(WalletWithdrawalIntegrationTest.MutableClockTestConfig.class)
@DisplayName(
    "Wallet Withdrawal Integration Tests (AC-WAL-3, AC-WAL-5, AC-WAL-8)"
        + " — concurrency covered separately")
class WalletWithdrawalIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-12-11T10:20:00Z");
  private static final String KEY = "withdraw-key-0001";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private final ObjectMapper objectMapper = new ObjectMapper();

  // Parses JSON numbers as BigDecimal so scale assertions observe the exact wire scale.
  private final ObjectMapper bigDecimalObjectMapper =
      new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private JwtService jwtService;
  @Autowired private Clock clock;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;

  @BeforeEach
  void setUp() {
    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(BASE);
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-WAL-3: withdraw 60.00 on 100.00 -> 200 balance 40.00 ledger+marker; 50.00 -> 422")
  void withdrawalDebitsBalanceAndRejectsInsufficientFunds() throws Exception {
    Player player = savePlayer("wdr@example.com", "wdr_user", PlayerStatus.ACTIVE);
    Wallet wallet = saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    MvcResult result =
        mockMvc
            .perform(withdrawalRequest(token, "withdraw-key-0002", "60.00"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.walletId").value(wallet.getId().toString()))
            .andExpect(jsonPath("$.type").value("WITHDRAWAL"))
            .andExpect(jsonPath("$.createdAt").value("2026-12-11T10:20:00Z"))
            .andReturn();

    JsonNode body = bigDecimalObjectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(body.get("amount").decimalValue()).isEqualByComparingTo(new BigDecimal("60.00"));
    assertThat(body.get("balanceAfter").decimalValue())
        .isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(result.getResponse().getContentAsString()).contains("\"amount\":60.00");

    Wallet updated = walletRepository.findById(wallet.getId()).orElseThrow();
    assertThat(updated.getBalance()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(updated.getBalance().scale()).isEqualTo(2);
    assertThat(updated.getUpdatedAt()).isEqualTo(BASE);
    assertThat(updated.getVersion()).isEqualTo(1L);

    LedgerEntry entry = ledgerEntryRepository.findAll().getFirst();
    assertThat(entry.getId().toString()).isEqualTo(body.get("transactionId").asText());
    assertThat(entry.getWalletId()).isEqualTo(wallet.getId());
    assertThat(entry.getType()).isEqualTo(TransactionType.WITHDRAWAL);
    assertThat(entry.getAmount()).isEqualByComparingTo(new BigDecimal("60.00"));
    assertThat(entry.getBalanceAfter()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(entry.getIdempotencyKey()).isEqualTo("withdraw-key-0002");
    assertThat(entry.getCreatedAt()).isEqualTo(BASE);

    IdempotencyRecord marker =
        idempotencyRecordRepository
            .findById(new IdempotencyRecord.Id(wallet.getId(), "withdraw-key-0002"))
            .orElseThrow();
    assertThat(marker.getRequestHash()).hasSize(64);
    assertThat(marker.getExpiresAt()).isEqualTo(BASE.plus(Duration.ofHours(24)));
    assertThat(marker.getResponseBody()).contains(body.get("transactionId").asText());

    mockMvc
        .perform(withdrawalRequest(token, "withdraw-key-0003", "50.00"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_FUNDS"))
        .andExpect(jsonPath("$.title").value("Insufficient Funds"))
        .andExpect(
            jsonPath("$.detail")
                .value("Requested withdrawal exceeds available play-money balance."))
        .andExpect(jsonPath("$.status").value(422))
        .andExpect(jsonPath("$.balanceAfter").doesNotExist());

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("AC-WAL-3: withdrawing exactly the available balance succeeds and leaves 0.00")
  void withdrawExactBalanceLeavesZero() throws Exception {
    Player player = savePlayer("exact@example.com", "exact_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);

    mockMvc
        .perform(withdrawalRequest(issueToken(player), KEY, "100.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(0.00));

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(BigDecimal.ZERO.setScale(2));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
  }

  @ParameterizedTest(name = "amount={0} -> 400 VALIDATION_ERROR, balance unchanged")
  @ValueSource(strings = {"0.99", "0.00", "-5.00", "10000.01", "10.999", "1.005"})
  @DisplayName("AC-WAL-5: out-of-bounds / excess-scale withdrawal amounts rejected with 400")
  void invalidWithdrawalAmountsRejected(String amount) throws Exception {
    Player player = savePlayer("badwdr@example.com", "badwdr_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    mockMvc
        .perform(withdrawalRequest(token, KEY, amount))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.status").value(400));

    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("100.00"));
  }

  @Test
  @DisplayName("AC-WAL-5: missing amount field rejected with 400 VALIDATION_ERROR")
  void missingWithdrawalAmountRejected() throws Exception {
    Player player = savePlayer("nowdr@example.com", "nowdr_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);

    mockMvc
        .perform(
            post("/v1/wallets/me/withdrawals")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issueToken(player))
                .header("Idempotency-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors[0].field").value("amount"));

    assertThat(ledgerEntryRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "BR-WAL-3: withdrawal replay returns original 200 once; same key with new amount 409")
  void withdrawalReplayReturnsOriginalAndConflictRejected() throws Exception {
    Player player = savePlayer("wdrreplay@example.com", "wdr_replay", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    MvcResult first =
        mockMvc
            .perform(withdrawalRequest(token, KEY, "60.00"))
            .andExpect(status().isOk())
            .andReturn();
    MvcResult replay =
        mockMvc
            .perform(withdrawalRequest(token, KEY, "60.00"))
            .andExpect(status().isOk())
            .andReturn();

    assertThat(replay.getResponse().getContentAsString())
        .isEqualTo(first.getResponse().getContentAsString());
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("40.00"));

    mockMvc
        .perform(withdrawalRequest(token, KEY, "50.00"))
        .andExpect(status().isConflict())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(
            jsonPath("$.type").value("https://casino.gnovoab.com/errors/idempotency-key-conflict"))
        .andExpect(jsonPath("$.title").value("Idempotency Key Conflict"))
        .andExpect(jsonPath("$.status").value(409))
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"))
        .andExpect(jsonPath("$.balanceAfter").doesNotExist());

    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("40.00"));
  }

  @Test
  @DisplayName("BR-WAL-3: Idempotency-Key reused from a deposit for a withdrawal conflicts 409")
  void depositKeyReusedForWithdrawalConflicts409() throws Exception {
    Player player = savePlayer("crossop@example.com", "cross_op", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10.00}"))
        .andExpect(status().isOk());

    mockMvc
        .perform(withdrawalRequest(token, KEY, "10.00"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("110.00"));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("BR-WAL-3/§5: withdrawal key replays until 24h expiry; at expires_at applies as new")
  void expiredWithdrawalKeyAppliesAsNewAtBoundary() throws Exception {
    Player player = savePlayer("wdrexpiry@example.com", "wdr_expiry", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("300.00"), Instant.EPOCH);

    String firstTxId =
        objectMapper
            .readTree(
                mockMvc
                    .perform(withdrawalRequest(issueToken(player), KEY, "100.00"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString())
            .get("transactionId")
            .asText();

    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(
        BASE.plus(Duration.ofHours(24)).minusSeconds(1));
    mockMvc
        .perform(withdrawalRequest(issueToken(player), KEY, "100.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(firstTxId));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);

    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(BASE.plus(Duration.ofHours(24)));
    MvcResult second =
        mockMvc
            .perform(withdrawalRequest(issueToken(player), KEY, "100.00"))
            .andExpect(status().isOk())
            .andReturn();
    String secondTxId =
        objectMapper
            .readTree(second.getResponse().getContentAsString())
            .get("transactionId")
            .asText();
    assertThat(secondTxId).isNotEqualTo(firstTxId);
    assertThat(ledgerEntryRepository.count()).isEqualTo(2);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("100.00"));
  }

  @Test
  @DisplayName(
      "Failed withdrawal (422) stores no idempotency marker, so a later top-up+retry succeeds")
  void insufficientWithdrawalDoesNotTombstoneKey() throws Exception {
    Player player = savePlayer("retry@example.com", "retry_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    mockMvc
        .perform(withdrawalRequest(token, KEY, "150.00"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_FUNDS"));

    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(idempotencyRecordRepository.count()).isZero();

    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "topup-key-0001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":100.00}"))
        .andExpect(status().isOk());

    mockMvc
        .perform(withdrawalRequest(token, KEY, "150.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(50.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(2);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("Missing, short, and overlong Idempotency-Key headers fail 400 VALIDATION_ERROR")
  void invalidIdempotencyKeyHeaderRejected() throws Exception {
    Player player = savePlayer("wdrhdr@example.com", "wdr_hdr", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    mockMvc
        .perform(
            post("/v1/wallets/me/withdrawals")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10.00}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(
            jsonPath("$.detail")
                .value("Header 'Idempotency-Key' is required and must be 8-128 characters."));

    for (String badKey : List.of("short", "x".repeat(129))) {
      mockMvc
          .perform(withdrawalRequest(token, badKey, "10.00"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    assertThat(ledgerEntryRepository.count()).isZero();
  }

  @Test
  @DisplayName("Unauthenticated and invalid-token withdrawal requests receive canonical 401")
  void unauthenticatedWithdrawalReceives401() throws Exception {
    mockMvc
        .perform(
            post("/v1/wallets/me/withdrawals")
                .header("Idempotency-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10.00}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    mockMvc
        .perform(withdrawalRequest("not-a-real-token", KEY, "10.00"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    assertThat(ledgerEntryRepository.count()).isZero();
  }

  @Test
  @DisplayName("AC-WAL-8: SELF_EXCLUDED player withdrawal receives 403 and appends nothing")
  void selfExcludedWithdrawalReceives403() throws Exception {
    Player excluded = savePlayer("exclwdr@example.com", "excl_wdr", PlayerStatus.SELF_EXCLUDED);
    saveWallet(excluded.getId(), new BigDecimal("100.00"), Instant.EPOCH);

    mockMvc
        .perform(withdrawalRequest(issueToken(excluded), KEY, "10.00"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(
            header()
                .string(
                    HttpHeaders.SET_COOKIE, containsString(RefreshCookieSupport.COOKIE_NAME + "=")))
        .andExpect(jsonPath("$.balanceAfter").doesNotExist());

    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(idempotencyRecordRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(excluded.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("100.00"));
  }

  @Test
  @DisplayName(
      "Lock timeout during withdrawal rolls back (503, no ledger/marker); same-key retry applies")
  void lockTimeoutRollsBack503ThenSameKeyRetrySucceedsOnce() throws Exception {
    Player player = savePlayer("wdrlock@example.com", "wdr_lock", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    try (LockHolder holder =
        holdLock("SELECT id FROM wallets WHERE player_id = ? FOR UPDATE", player.getId())) {
      long startedNanos = System.nanoTime();
      mockMvc
          .perform(withdrawalRequest(token, KEY, "60.00"))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
          .andExpect(jsonPath("$.status").value(503));
      assertThat(Duration.ofNanos(System.nanoTime() - startedNanos))
          .isLessThan(Duration.ofSeconds(5));
      assertThat(ledgerEntryRepository.count()).isZero();
      assertThat(idempotencyRecordRepository.count()).isZero();
      assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
          .isEqualByComparingTo(new BigDecimal("100.00"));
    }

    mockMvc
        .perform(withdrawalRequest(token, KEY, "60.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(40.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("Missing wallet row on withdrawal: 500 invariant, playerId logged server-side only")
  void missingWalletWithdrawalLogsPlayerIdAndReturns500() throws Exception {
    Player player = savePlayer("wdrnowal@example.com", "wdr_nowal", PlayerStatus.ACTIVE);
    String token = issueToken(player);

    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(root.getLoggerContext());
    appender.start();
    root.addAppender(appender);
    MvcResult result;
    try {
      result =
          mockMvc
              .perform(withdrawalRequest(token, KEY, "10.00"))
              .andExpect(status().isInternalServerError())
              .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
              .andReturn();
    } finally {
      root.detachAppender(appender);
      appender.stop();
    }

    assertThat(appender.list)
        .anySatisfy(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.ERROR);
          assertThat(event.getFormattedMessage()).contains(player.getId().toString());
        });
    assertThat(result.getResponse().getContentAsString())
        .doesNotContain(player.getId().toString())
        .doesNotContain("\"balanceAfter\"");
    assertThat(walletRepository.count()).isZero();
    assertThat(ledgerEntryRepository.count()).isZero();
  }

  @Test
  @DisplayName("OpenAPI /v3/api-docs documents POST /v1/wallets/me/withdrawals as withdrawFunds")
  void openApiDocsIncludeWithdrawalEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.paths['/v1/wallets/me/withdrawals'].post.operationId")
                .value("withdrawFunds"))
        .andExpect(jsonPath("$.paths['/v1/wallets/me/withdrawals'].post.responses['422']").exists())
        .andExpect(jsonPath("$.paths['/v1/wallets/me/withdrawals'].post.responses['503']").exists())
        .andExpect(jsonPath("$.components.schemas.WalletMutationRequest").exists())
        .andExpect(jsonPath("$.components.schemas.WalletTransactionResponse").exists());
  }

  private LockHolder holdLock(String sql, Object... args) throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CountDownLatch acquired = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
    Future<?> future =
        executor.submit(() ->
            txTemplate.executeWithoutResult(status -> {
              jdbcTemplate.queryForList(sql, args);
              acquired.countDown();
              try {
                release.await(20, TimeUnit.SECONDS);
              } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
              }
            }));
    assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();
    return new LockHolder(executor, future, release);
  }

  private record LockHolder(ExecutorService executor, Future<?> future, CountDownLatch release)
      implements AutoCloseable {

    @Override
    public void close() throws Exception {
      release.countDown();
      try {
        future.get(10, TimeUnit.SECONDS);
      } finally {
        executor.shutdownNow();
      }
    }
  }

  private MockHttpServletRequestBuilder withdrawalRequest(
      String token, String key, String amountJson) {
    return post("/v1/wallets/me/withdrawals")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"amount\":" + amountJson + "}");
  }

  private String issueToken(Player player) {
    return jwtService.issueAccessToken(player.getId(), player.getUsername());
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

  private Wallet saveWallet(UUID playerId, BigDecimal balance, Instant updatedAt) {
    return walletRepository.saveAndFlush(
        new Wallet(UUID.randomUUID(), playerId, balance, Wallet.CURRENCY_PLAY, updatedAt));
  }

  static final class MutableClock extends Clock {
    private final AtomicReference<Instant> instant;

    MutableClock(Instant initial) {
      this.instant = new AtomicReference<>(initial);
    }

    void setInstant(Instant newInstant) {
      instant.set(newInstant);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Objects.requireNonNull(instant.get());
    }
  }

  @TestConfiguration
  static class MutableClockTestConfig {
    static final MutableClock MUTABLE_CLOCK = new MutableClock(BASE);

    @Bean
    @Primary
    MutableClock mutableClock() {
      return MUTABLE_CLOCK;
    }
  }
}
