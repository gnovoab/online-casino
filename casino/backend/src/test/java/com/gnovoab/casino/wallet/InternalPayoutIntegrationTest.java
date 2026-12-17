package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.InternalSecurityTestTokens;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=500", "casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(InternalWalletTestSupport.ClockConfig.class)
@DisplayName("Internal PAYOUT Integration Tests (AC-WG-1/4/5/7/8/12/15/16, TM-H4)")
class InternalPayoutIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalWalletTestSupport.registerServiceProperties(registry);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private Clock clock;
  @Autowired private MeterRegistry meterRegistry;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName("AC-WG-1: full WAGER then PAYOUT round credits 12.50 and returns 110.00")
  void fullRoundHappyPath() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "wagers",
                "wager:round-001",
                "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(97.50));

    mockMvc
        .perform(
            mutate(
                player.getId(),
                "payouts",
                "payout:round-001",
                "{\"amount\":12.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.type").value("PAYOUT"))
        .andExpect(jsonPath("$.amount").value(12.50))
        .andExpect(jsonPath("$.balanceAfter").value(110.00))
        .andExpect(jsonPath("$.gameId").value("classic-3reel"))
        .andExpect(jsonPath("$.externalReferenceId").value("round-001"));

    assertThat(ledgerEntryRepository.findAll())
        .extracting(LedgerEntry::getType)
        .containsExactlyInAnyOrder(TransactionType.WAGER, TransactionType.PAYOUT);
    assertThat(meterRegistry.find("casino.wallet.game_transactions.total").counters())
        .allSatisfy(counter -> {
          assertThat(counter.getId().getTag("operation")).isNotNull();
          assertThat(counter.getId().getTags().toString())
              .doesNotContain(player.getId().toString())
              .doesNotContain("round-001");
        });
  }

  @Test
  @DisplayName("AC-WG-4: PAYOUT Tier 1 within 24h and Tier 2 permanent replay after purge")
  void payoutTwoTierReplay() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-003", "wager:round-003", "2.50");
    String payoutBody =
        "{\"amount\":5.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-003\"}";
    MvcResult first =
        mockMvc
            .perform(mutate(player.getId(), "payouts", "payout:round-003", payoutBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.balanceAfter").value(102.50))
            .andReturn();
    String txId =
        objectMapper
            .readTree(first.getResponse().getContentAsString())
            .get("transactionId")
            .asText();

    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(23)));
    mockMvc
        .perform(mutate(player.getId(), "payouts", "payout:round-003", payoutBody))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(102.50));

    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(25)));
    idempotencyRecordRepository.deleteAll();
    long ledgerCount = ledgerEntryRepository.count();
    mockMvc
        .perform(mutate(player.getId(), "payouts", "payout:round-003-new", payoutBody))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(102.50));
    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCount);
    assertThat(idempotencyRecordRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("102.50");
  }

  @Test
  @DisplayName("AC-WG-5: WAGER key reused on PAYOUT and Tier 2 payout conflicts return 409")
  void payoutConflicts() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-004", "wager:round-004", "5.00");
    String payoutBody =
        "{\"amount\":10.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-004\"}";

    mockMvc
        .perform(mutate(player.getId(), "payouts", "wager:round-004", payoutBody))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    mockMvc
        .perform(mutate(player.getId(), "payouts", "payout:round-004", payoutBody))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            mutate(
                player.getId(),
                "payouts",
                "payout:round-004-new",
                "{\"amount\":11.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-004\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));

    mockMvc
        .perform(
            mutate(
                player.getId(),
                "payouts",
                "payout:round-004-new",
                "{\"amount\":10.00,\"gameId\":\"fruit-5reel\",\"externalReferenceId\":\"round-004\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("105.00");
  }

  @Test
  @DisplayName("AC-WG-7: self-excluded PAYOUT succeeds at T0+1h and exact T0+48h boundary")
  void selfExcludedPayoutWithinWindowAndBoundary() throws Exception {
    Player player1 = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player1.getId(), "round-005", "wager:round-005", "5.00");
    exclude(player1.getId());
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(1)));
    mockMvc
        .perform(
            mutate(
                player1.getId(),
                "payouts",
                "payout:round-005",
                "{\"amount\":25.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-005\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(120.00));
    assertThat(playerRepository.findById(player1.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);

    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    Player player2 = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player2.getId(), "round-006", "wager:round-006", "5.00");
    exclude(player2.getId());
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(48)));
    mockMvc
        .perform(
            mutate(
                player2.getId(),
                "payouts",
                "payout:round-006",
                "{\"amount\":25.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-006\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(120.00));
    assertThat(playerRepository.findById(player2.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);
    assertThat(anomalyCount("self_excluded_settlement")).isGreaterThanOrEqualTo(2.0);
  }

  @Test
  @DisplayName("AC-WG-8: unbacked PAYOUT returns 422 WAGER_NOT_FOUND for ACTIVE and SELF_EXCLUDED")
  void unbackedPayout() throws Exception {
    Player active = savePlayer(PlayerStatus.ACTIVE, "100.00");
    Player excluded = savePlayer(PlayerStatus.SELF_EXCLUDED, "100.00");
    for (Player player : new Player[] {active, excluded}) {
      mockMvc
          .perform(
              mutate(
                  player.getId(),
                  "payouts",
                  "payout:round-never",
                  "{\"amount\":50.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-never\"}"))
          .andExpect(status().isUnprocessableEntity())
          .andExpect(jsonPath("$.errorCode").value("WAGER_NOT_FOUND"));
      assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
          .isEqualByComparingTo("100.00");
    }
    assertThat(anomalyCount("wager_not_found")).isGreaterThanOrEqualTo(2.0);
  }

  @Test
  @DisplayName("AC-WG-15: PAYOUT with mismatched gameId returns 409 GAME_MISMATCH")
  void payoutGameMismatch() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-007", "wager:round-007", "5.00");
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "payouts",
                "payout:round-007",
                "{\"amount\":10.00,\"gameId\":\"fruit-5reel\",\"externalReferenceId\":\"round-007\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("GAME_MISMATCH"));
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
    assertThat(anomalyCount("game_mismatch")).isGreaterThanOrEqualTo(1.0);
  }

  @Test
  @DisplayName("AC-WG-16: expired self-excluded window 422; settled payout replay after 48h 200")
  void payoutWindowExpiredAndSettledReplay() throws Exception {
    Player expiredPlayer = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(expiredPlayer.getId(), "round-008", "wager:round-008", "5.00");
    exclude(expiredPlayer.getId());
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(48)).plusSeconds(1));
    mockMvc
        .perform(
            mutate(
                expiredPlayer.getId(),
                "payouts",
                "payout:round-008",
                "{\"amount\":25.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-008\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("PAYOUT_WINDOW_EXPIRED"));
    assertThat(walletRepository.findByPlayerId(expiredPlayer.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
    assertThat(anomalyCount("window_expired")).isGreaterThanOrEqualTo(1.0);

    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    Player settledPlayer = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(settledPlayer.getId(), "round-009", "wager:round-009", "5.00");
    exclude(settledPlayer.getId());
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(1)));
    MvcResult settled =
        mockMvc
            .perform(
                mutate(
                    settledPlayer.getId(),
                    "payouts",
                    "payout:round-009",
                    "{\"amount\":25.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-009\"}"))
            .andExpect(status().isOk())
            .andReturn();
    String txId =
        objectMapper
            .readTree(settled.getResponse().getContentAsString())
            .get("transactionId")
            .asText();
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(49)));
    idempotencyRecordRepository.deleteAll();
    mockMvc
        .perform(
            mutate(
                settledPlayer.getId(),
                "payouts",
                "payout:round-009-retry",
                "{\"amount\":25.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-009\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(120.00));
  }

  @Test
  @DisplayName("TM-H4: payout 0.00 rejected 400; high-multiplier within cap succeeds with anomaly")
  void zeroWinRejectedAndHighMultiplierMetric() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-high", "wager:round-high", "1.00");
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "payouts",
                "payout:round-zero",
                "{\"amount\":0.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-high\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

    mockMvc
        .perform(
            mutate(
                player.getId(),
                "payouts",
                "payout:round-high",
                "{\"amount\":1000.01,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-high\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(1099.01));
    assertThat(anomalyCount("high_multiplier")).isGreaterThanOrEqualTo(1.0);
  }

  @Test
  @DisplayName("AC-WG-12: payout lock timeout returns 503 clean rollback and retry succeeds")
  void payoutLockTimeoutRollsBack() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-012", "wager:round-012", "5.00");
    String body =
        "{\"amount\":10.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-012\"}";
    try (LockHolder holder =
        holdLock("SELECT id FROM wallets WHERE player_id = ? FOR UPDATE", player.getId())) {
      mockMvc
          .perform(mutate(player.getId(), "payouts", "payout:round-012", body))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
    }
    assertThat(ledgerEntryRepository.findAll())
        .extracting(LedgerEntry::getType)
        .containsExactly(TransactionType.WAGER);
    mockMvc
        .perform(mutate(player.getId(), "payouts", "payout:round-012", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(105.00));
  }

  @Test
  @DisplayName("Existing player check: unknown player id returns 404 PLAYER_NOT_FOUND")
  void unknownPlayerPayoutReturns404() throws Exception {
    mockMvc
        .perform(
            mutate(
                UUID.randomUUID(),
                "payouts",
                "payout:round-missing",
                "{\"amount\":10.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-missing\"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));
  }

  private void wager(UUID playerId, String externalRef, String key, String amount)
      throws Exception {
    mockMvc
        .perform(
            mutate(
                playerId,
                "wagers",
                key,
                "{\"amount\":"
                    + amount
                    + ",\"gameId\":\"classic-3reel\",\"externalReferenceId\":\""
                    + externalRef
                    + "\"}"))
        .andExpect(status().isOk());
  }

  private MockHttpServletRequestBuilder mutate(
      UUID playerId, String action, String key, String body) {
    return post("/v1/internal/wallets/" + playerId + "/" + action)
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer "
                + InternalSecurityTestTokens.validServiceToken(
                    InternalWalletTestSupport.CLOCK.instant()))
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private void exclude(UUID playerId) {
    Player player = playerRepository.findById(playerId).orElseThrow();
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(player);
  }

  private Player savePlayer(PlayerStatus status, String balance) {
    UUID id = UUID.randomUUID();
    Player player =
        playerRepository.saveAndFlush(
            new Player(
                id,
                "Jane",
                "Doe",
                LocalDate.of(1992, 5, 14),
                "10 Downing Street",
                "London",
                "SW1A 2AA",
                "GB",
                "payout-" + id + "@example.com",
                "payout_" + id.toString().substring(0, 8),
                "$2a$10$hash",
                status,
                clock.instant()));
    walletRepository.saveAndFlush(
        new Wallet(
            UUID.randomUUID(),
            player.getId(),
            new BigDecimal(balance),
            Wallet.CURRENCY_PLAY,
            clock.instant()));
    return player;
  }

  private double anomalyCount(String reason) {
    return java.util.Objects.requireNonNull(
            meterRegistry
                .find("casino.wallet.payout_anomaly.total")
                .tag("reason", reason)
                .counter())
        .count();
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
}
