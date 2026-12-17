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
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import com.gnovoab.casino.wallet.service.WalletService;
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
@Import(WalletDepositIntegrationTest.MutableClockTestConfig.class)
@DisplayName("Wallet Deposit Integration Tests (AC-WAL-1, AC-WAL-2, AC-WAL-5, AC-WAL-8, AC-WAL-9)")
class WalletDepositIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-12-11T10:20:00Z");
  private static final String KEY = "deposit-key-0001";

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
  @Autowired private WalletService walletService;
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
      "AC-WAL-1: deposit credits balance, bumps updatedAt, appends ledger and marker atomically")
  void happyDepositCreditsBalanceAndAppendsLedger() throws Exception {
    Player player = savePlayer("dep@example.com", "dep_user", PlayerStatus.ACTIVE);
    Wallet wallet = saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    MvcResult result =
        mockMvc
            .perform(depositRequest(token, KEY, "250.00"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.walletId").value(wallet.getId().toString()))
            .andExpect(jsonPath("$.type").value("DEPOSIT"))
            .andExpect(jsonPath("$.createdAt").value("2026-12-11T10:20:00Z"))
            .andReturn();

    JsonNode body = bigDecimalObjectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(body.get("amount").decimalValue()).isEqualByComparingTo(new BigDecimal("250.00"));
    assertThat(body.get("balanceAfter").decimalValue())
        .isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(result.getResponse().getContentAsString()).contains("\"amount\":250.00");

    Wallet updated = walletRepository.findById(wallet.getId()).orElseThrow();
    assertThat(updated.getBalance()).isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(updated.getBalance().scale()).isEqualTo(2);
    assertThat(updated.getUpdatedAt()).isEqualTo(BASE);
    assertThat(updated.getVersion()).isEqualTo(1L);

    LedgerEntry entry = ledgerEntryRepository.findAll().getFirst();
    assertThat(entry.getId().toString()).isEqualTo(body.get("transactionId").asText());
    assertThat(entry.getWalletId()).isEqualTo(wallet.getId());
    assertThat(entry.getType()).isEqualTo(TransactionType.DEPOSIT);
    assertThat(entry.getAmount()).isEqualByComparingTo(new BigDecimal("250.00"));
    assertThat(entry.getBalanceAfter()).isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(entry.getIdempotencyKey()).isEqualTo(KEY);
    assertThat(entry.getCreatedAt()).isEqualTo(BASE);

    IdempotencyRecord marker =
        idempotencyRecordRepository
            .findById(new IdempotencyRecord.Id(wallet.getId(), KEY))
            .orElseThrow();
    assertThat(marker.getRequestHash()).hasSize(64);
    assertThat(marker.getExpiresAt()).isEqualTo(BASE.plus(Duration.ofHours(24)));
    assertThat(marker.getResponseBody()).contains(body.get("transactionId").asText());
  }

  @Test
  @DisplayName("AC-WAL-5: boundary amounts 1.00 and 10000.00 are accepted")
  void boundaryAmountsAccepted() throws Exception {
    Player player = savePlayer("bounds@example.com", "bounds_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);
    String token = issueToken(player);

    mockMvc
        .perform(depositRequest(token, "deposit-0010", "1.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(1.00));
    mockMvc
        .perform(depositRequest(token, "deposit-0011", "10000.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(10001.00));

    assertThat(ledgerEntryRepository.count()).isEqualTo(2);
  }

  @ParameterizedTest(name = "amount={0} -> 400 VALIDATION_ERROR, balance unchanged")
  @ValueSource(strings = {"0.99", "0.00", "-5.00", "10000.01", "10.999", "1.005"})
  @DisplayName("AC-WAL-5: out-of-bounds / excess-scale amounts rejected with canonical 400")
  void invalidAmountsRejected(String amount) throws Exception {
    Player player = savePlayer("badamt@example.com", "badamt_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"), Instant.EPOCH);
    String token = issueToken(player);

    mockMvc
        .perform(depositRequest(token, KEY, amount))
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
  void missingAmountRejected() throws Exception {
    Player player = savePlayer("noamt@example.com", "noamt_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);

    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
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
  @DisplayName("AC-WAL-2: replay same key+payload returns original 200 once; different payload 409")
  void replayReturnsOriginalAndConflictRejected() throws Exception {
    Player player = savePlayer("replay@example.com", "replay_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);
    String token = issueToken(player);

    MvcResult first =
        mockMvc
            .perform(depositRequest(token, KEY, "250.00"))
            .andExpect(status().isOk())
            .andReturn();
    MvcResult replay =
        mockMvc
            .perform(depositRequest(token, KEY, "250.00"))
            .andExpect(status().isOk())
            .andReturn();

    assertThat(replay.getResponse().getContentAsString())
        .isEqualTo(first.getResponse().getContentAsString());
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("250.00"));

    mockMvc
        .perform(depositRequest(token, KEY, "500.00"))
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
        .isEqualByComparingTo(new BigDecimal("250.00"));
  }

  @Test
  @DisplayName(
      "AC-WAL-2/§5: key replays until 24h expiry; at expires_at it applies as a new deposit")
  void expiredKeyAppliesAsNewDepositAtBoundary() throws Exception {
    Player player = savePlayer("expiry@example.com", "expiry_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);

    String firstTxId =
        objectMapper
            .readTree(
                mockMvc
                    .perform(depositRequest(issueToken(player), KEY, "100.00"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString())
            .get("transactionId")
            .asText();

    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(
        BASE.plus(Duration.ofHours(24)).minusSeconds(1));
    mockMvc
        .perform(depositRequest(issueToken(player), KEY, "100.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(firstTxId));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);

    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(BASE.plus(Duration.ofHours(24)));
    MvcResult second =
        mockMvc
            .perform(depositRequest(issueToken(player), KEY, "100.00"))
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
        .isEqualByComparingTo(new BigDecimal("200.00"));
  }

  @Test
  @DisplayName("Missing, short, and overlong Idempotency-Key headers fail 400 VALIDATION_ERROR")
  void invalidIdempotencyKeyHeaderRejected() throws Exception {
    Player player = savePlayer("hdr@example.com", "hdr_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);
    String token = issueToken(player);

    // Missing header entirely.
    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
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
          .perform(depositRequest(token, badKey, "10.00"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    assertThat(ledgerEntryRepository.count()).isZero();
  }

  @Test
  @DisplayName("Unauthenticated and invalid-token deposit requests receive canonical 401")
  void unauthenticatedDepositReceives401() throws Exception {
    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header("Idempotency-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10.00}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    mockMvc
        .perform(depositRequest("not-a-real-token", KEY, "10.00"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    assertThat(ledgerEntryRepository.count()).isZero();
  }

  @Test
  @DisplayName("AC-WAL-8: SELF_EXCLUDED player deposit receives 403 and appends nothing")
  void selfExcludedDepositReceives403() throws Exception {
    Player excluded = savePlayer("excldep@example.com", "excl_dep", PlayerStatus.SELF_EXCLUDED);
    saveWallet(excluded.getId(), new BigDecimal("100.00"), Instant.EPOCH);

    mockMvc
        .perform(depositRequest(issueToken(excluded), KEY, "10.00"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(
            header()
                .string(
                    HttpHeaders.SET_COOKIE, containsString(RefreshCookieSupport.COOKIE_NAME + "=")))
        .andExpect(jsonPath("$.balanceAfter").doesNotExist());

    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(excluded.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("100.00"));
  }

  @Test
  @DisplayName(
      "Lock timeout during deposit rolls back (503, no tombstone); retry same key applies once")
  void lockTimeoutRollsBack503ThenSameKeyRetrySucceedsOnce() throws Exception {
    Player player = savePlayer("lockt@example.com", "lockt_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);
    String token = issueToken(player);

    try (LockHolder holder =
        holdLock("SELECT id FROM wallets WHERE player_id = ? FOR UPDATE", player.getId())) {
      long startedNanos = System.nanoTime();
      mockMvc
          .perform(depositRequest(token, KEY, "250.00"))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
          .andExpect(jsonPath("$.status").value(503));
      assertThat(Duration.ofNanos(System.nanoTime() - startedNanos))
          .isLessThan(Duration.ofSeconds(5));
      assertThat(ledgerEntryRepository.count()).isZero();
      assertThat(idempotencyRecordRepository.count()).isZero();
      assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
          .isEqualByComparingTo(Wallet.ZERO_BALANCE);
    }

    mockMvc
        .perform(depositRequest(token, KEY, "250.00"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(250.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "Concurrent deposits with distinct keys serialize on locks; final balance is the sum")
  void concurrentDepositsSerialize() throws Exception {
    Player player = savePlayer("conc@example.com", "conc_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);

    List<WalletTransactionResponse> results =
        runConcurrentDeposits(
            player.getId(),
            List.of("conc-key-00001", "conc-key-00002"),
            new BigDecimal("100.00"),
            new BigDecimal("150.00"));

    assertThat(results).hasSize(2);
    assertThat(results.stream().map(WalletTransactionResponse::transactionId).distinct().count())
        .isEqualTo(2);
    // Whichever deposit commits second observes the summed 250.00; the first observes its own
    // amount.
    assertThat(results.stream().map(WalletTransactionResponse::balanceAfter).toList())
        .contains(new BigDecimal("250.00"))
        .filteredOn(balance -> balance.compareTo(new BigDecimal("250.00")) != 0)
        .singleElement()
        .satisfies(balance ->
            assertThat(balance).isIn(new BigDecimal("100.00"), new BigDecimal("150.00")));
    assertThat(ledgerEntryRepository.count()).isEqualTo(2);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("250.00"));
  }

  @Test
  @DisplayName(
      "AC-WAL-9: concurrent identical key+payload applies once; both callers get same transaction")
  void concurrentSameKeyAppliesOnce() throws Exception {
    Player player = savePlayer("samekey@example.com", "samekey_user", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), Wallet.ZERO_BALANCE, Instant.EPOCH);

    List<WalletTransactionResponse> results =
        runConcurrentDeposits(
            player.getId(), List.of(KEY, KEY), new BigDecimal("100.00"), new BigDecimal("100.00"));

    assertThat(results).hasSize(2);
    assertThat(results.get(0).transactionId()).isEqualTo(results.get(1).transactionId());
    assertThat(results.get(0)).isEqualTo(results.get(1));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("100.00"));
  }

  @Test
  @DisplayName(
      "Missing wallet row on deposit: 500 invariant, playerId logged server-side only (PD-1)")
  void missingWalletDepositLogsPlayerIdAndReturns500() throws Exception {
    Player player = savePlayer("nowal@example.com", "nowal_user", PlayerStatus.ACTIVE);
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
              .perform(depositRequest(token, KEY, "10.00"))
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
  @DisplayName("OpenAPI /v3/api-docs documents POST /v1/wallets/me/deposits as depositFunds")
  void openApiDocsIncludeDepositEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.paths['/v1/wallets/me/deposits'].post.operationId").value("depositFunds"))
        .andExpect(jsonPath("$.paths['/v1/wallets/me/deposits'].post.responses['503']").exists())
        .andExpect(jsonPath("$.components.schemas.WalletMutationRequest").exists())
        .andExpect(jsonPath("$.components.schemas.WalletTransactionResponse").exists());
  }

  private List<WalletTransactionResponse> runConcurrentDeposits(
      UUID playerId, List<String> keys, BigDecimal firstAmount, BigDecimal secondAmount)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<WalletTransactionResponse> first =
          pool.submit(() -> {
            ready.countDown();
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            return walletService.deposit(playerId, keys.get(0), firstAmount);
          });
      Future<WalletTransactionResponse> second =
          pool.submit(() -> {
            ready.countDown();
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            return walletService.deposit(playerId, keys.get(1), secondAmount);
          });
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      return List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
    } finally {
      pool.shutdownNow();
    }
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

  private MockHttpServletRequestBuilder depositRequest(
      String token, String key, String amountJson) {
    return post("/v1/wallets/me/deposits")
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
