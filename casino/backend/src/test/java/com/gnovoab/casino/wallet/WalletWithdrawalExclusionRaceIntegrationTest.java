package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.SelfExclusionTransactionService;
import com.gnovoab.casino.player.service.SelfExclusionTransactionService.SelfExclusionActivation;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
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
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Long lock timeout: the deterministic race holds the players row lock while flipping
// ACTIVE->SELF_EXCLUDED so the withdrawal (already past the JWT filter's ACTIVE check) blocks on
// that lock, then observes the committed exclusion under its own in-transaction re-check.
@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=10000", "casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Wallet Withdrawal Exclusion Race Integration Tests (AC-SE-8, AC-WAL-8, lock order)")
class WalletWithdrawalExclusionRaceIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private SelfExclusionTransactionService selfExclusionTransactionService;
  @Autowired private WalletService walletService;
  @Autowired private JwtService jwtService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-SE-8: self-exclusion commits before withdrawal acquires the player lock -> 403"
          + " SELF_EXCLUDED, balance unchanged, no ledger/marker")
  void exclusionCommittingBeforeWithdrawalBlocksDebit() throws Exception {
    Player player = savePlayer("race@example.com", "race_user");
    saveWallet(player.getId(), new BigDecimal("100.00"));
    String token = jwtService.issueAccessToken(player.getId(), player.getUsername());

    ExecutorService executor = Executors.newSingleThreadExecutor();
    CountDownLatch holdingLock = new CountDownLatch(1);
    TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
    Future<?> flipFuture =
        executor.submit(() ->
            txTemplate.executeWithoutResult(status -> {
              Player locked = playerRepository.findByIdForUpdate(player.getId()).orElseThrow();
              locked.setStatus(PlayerStatus.SELF_EXCLUDED);
              playerRepository.saveAndFlush(locked);
              holdingLock.countDown();
              try {
                // Hold the flipped-but-uncommitted row briefly so the withdrawal blocks on the
                // players lock, then commit the exclusion.
                Thread.sleep(1500);
              } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
              }
            }));
    try {
      assertThat(holdingLock.await(10, TimeUnit.SECONDS)).isTrue();

      mockMvc
          .perform(
              post("/v1/wallets/me/withdrawals")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", "race-key-00001")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":80.00}"))
          .andExpect(status().isForbidden())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(
              header()
                  .string(
                      HttpHeaders.SET_COOKIE,
                      containsString(RefreshCookieSupport.COOKIE_NAME + "=")))
          .andExpect(jsonPath("$.balanceAfter").doesNotExist());
    } finally {
      executor.shutdown();
      flipFuture.get(15, TimeUnit.SECONDS);
    }

    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(new BigDecimal("100.00"));
    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(idempotencyRecordRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "AC-SE-8/AC-WAL-4: racing self-exclusion and withdrawal never deadlocks; outcome is either"
          + " debit-then-exclude or exclude-then-403 with invariants intact")
  void racingSelfExclusionAndWithdrawalNeverDeadlockOrOverdraw() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 10; round++) {
        int roundIndex = round;
        Player player = savePlayer("race" + round + "@example.com", "race_user_" + round);
        Wallet wallet = saveWallet(player.getId(), new BigDecimal("100.00"));
        String identityHash = "identity-hash-race-" + round;
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        Future<String> exclusionFuture =
            pool.submit(() -> {
              ready.countDown();
              assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
              SelfExclusionActivation activation =
                  selfExclusionTransactionService.activateSelfExclusion(
                      player.getId(),
                      identityHash,
                      SelfExclusionDuration.SIX_MONTHS,
                      "corr-" + roundIndex);
              assertThat(activation).isInstanceOf(SelfExclusionActivation.Activated.class);
              return "EXCLUDED";
            });
        Future<WithdrawalOutcome> withdrawalFuture =
            pool.submit(() -> {
              ready.countDown();
              assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
              try {
                WalletTransactionResponse response =
                    walletService.withdraw(
                        player.getId(), "race-key-" + roundIndex, new BigDecimal("80.00"));
                return new WithdrawalOutcome("OK", response.balanceAfter());
              } catch (CasinoException ex) {
                assertThat(ex.getStatus().value()).as("round %d", roundIndex).isEqualTo(403);
                assertThat(ex.getErrorCode()).isEqualTo("SELF_EXCLUDED");
                return new WithdrawalOutcome("SELF_EXCLUDED", null);
              }
            });

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        assertThat(exclusionFuture.get(30, TimeUnit.SECONDS))
            .as("round %d", round)
            .isEqualTo("EXCLUDED");
        WithdrawalOutcome outcome = withdrawalFuture.get(30, TimeUnit.SECONDS);

        assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
            .as("round %d", round)
            .isEqualTo(PlayerStatus.SELF_EXCLUDED);
        List<LedgerEntry> entries =
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getWalletId().equals(wallet.getId()))
                .toList();
        Integer markerCount =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_records WHERE wallet_id = ?",
                Integer.class,
                wallet.getId());
        BigDecimal finalBalance =
            walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance();

        if ("OK".equals(outcome.status())) {
          assertThat(outcome.balanceAfter()).as("round %d", round).isEqualByComparingTo("20.00");
          assertThat(finalBalance).as("round %d", round).isEqualByComparingTo("20.00");
          assertThat(entries).as("round %d", round).hasSize(1);
          assertThat(entries.getFirst().getType()).isEqualTo(TransactionType.WITHDRAWAL);
          assertThat(entries.getFirst().getAmount()).isEqualByComparingTo("80.00");
          assertThat(entries.getFirst().getBalanceAfter()).isEqualByComparingTo("20.00");
          assertThat(markerCount).as("round %d", round).isEqualTo(1);
        } else {
          assertThat(outcome.status()).isEqualTo("SELF_EXCLUDED");
          assertThat(finalBalance).as("round %d", round).isEqualByComparingTo("100.00");
          assertThat(entries).as("round %d", round).isEmpty();
          assertThat(markerCount).as("round %d", round).isZero();
        }
      }
    } finally {
      pool.shutdownNow();
    }
  }

  private Player savePlayer(String email, String username) {
    Player player =
        new Player(
            UUID.randomUUID(),
            "Jane",
            "Doe",
            LocalDate.of(1992, 5, 15),
            "10 Downing St",
            "London",
            "SW1A 2AA",
            "GB",
            email,
            username,
            "$2a$10$dummyhashfortestingonly123456789012345678901234567890",
            PlayerStatus.ACTIVE,
            clock.instant());
    return playerRepository.saveAndFlush(player);
  }

  private Wallet saveWallet(UUID playerId, BigDecimal balance) {
    return walletRepository.saveAndFlush(
        new Wallet(UUID.randomUUID(), playerId, balance, Wallet.CURRENCY_PLAY, clock.instant()));
  }

  private record WithdrawalOutcome(String status, @Nullable BigDecimal balanceAfter) {}
}
