package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.SelfExclusionTransactionService;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.RefundReason;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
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
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=5000"})
@ActiveProfiles("dev")
@Testcontainers
@Import(InternalWalletTestSupport.ClockConfig.class)
@DisplayName("Internal Wallet Deterministic Concurrency Tests (AC-WG-3/4/6, mixed workload)")
class InternalWalletConcurrencyIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalWalletTestSupport.registerServiceProperties(registry);
  }

  @Autowired private WalletService walletService;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private SelfExclusionTransactionService selfExclusionTransactionService;
  @Autowired private IdentityHashService identityHashService;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    clean();
  }

  @Test
  @DisplayName("AC-WG-3: two concurrent 8.00 WAGERs on 10.00 never overdraw across 25 iterations")
  void concurrentWagersNeverOverdraw() throws Exception {
    for (int i = 0; i < 25; i++) {
      Player player = savePlayer("10.00");
      ExecutorService pool = Executors.newFixedThreadPool(2);
      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      try {
        Callable<String> wager =
            () -> {
              ready.countDown();
              assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
              try {
                walletService.debitGameWager(
                    player.getId(),
                    "wager:conc-" + UUID.randomUUID().toString().substring(0, 8),
                    new BigDecimal("8.00"),
                    "round-conc-" + UUID.randomUUID(),
                    "classic-3reel",
                    "slot-engine");
                return "OK";
              } catch (CasinoException ex) {
                return ex.getErrorCode();
              }
            };
        Future<String> first = pool.submit(wager);
        Future<String> second = pool.submit(wager);
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        List<String> outcomes =
            List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
        assertThat(outcomes).containsExactlyInAnyOrder("OK", "INSUFFICIENT_FUNDS");
        assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
            .isEqualByComparingTo("2.00");
        assertThat(
                ledgerEntryRepository.findAll().stream()
                    .filter(entry ->
                        entry
                            .getWalletId()
                            .equals(
                                walletRepository
                                    .findByPlayerId(player.getId())
                                    .orElseThrow()
                                    .getId()))
                    .count())
            .isEqualTo(1);
      } finally {
        pool.shutdownNow();
      }
      clean();
    }
  }

  @Test
  @DisplayName("Concurrent identical WAGER with same Idempotency-Key applies once and 2x 200")
  void concurrentSameKeyWagerAppliesOnce() throws Exception {
    Player player = savePlayer("100.00");
    List<WalletTransactionResponse> results =
        runConcurrent(
            2,
            index ->
                () ->
                    walletService.debitGameWager(
                        player.getId(),
                        "wager:same-key-01",
                        new BigDecimal("5.00"),
                        "round-same-key",
                        "classic-3reel",
                        "slot-engine"));
    assertThat(results).hasSize(2);
    assertThat(results.get(0).transactionId()).isEqualTo(results.get(1).transactionId());
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  @Test
  @DisplayName(
      "Concurrent identical externalReferenceId with two Idempotency-Keys returns 2x 200 once")
  void concurrentDifferentKeysSameExternalRefAppliesOnce() throws Exception {
    Player player = savePlayer("100.00");
    List<WalletTransactionResponse> results =
        runConcurrent(
            2,
            index ->
                () ->
                    walletService.debitGameWager(
                        player.getId(),
                        "wager:diff-key-0" + index,
                        new BigDecimal("5.00"),
                        "round-diff-key",
                        "classic-3reel",
                        "slot-engine"));
    assertThat(results).hasSize(2);
    assertThat(results.get(0).transactionId()).isEqualTo(results.get(1).transactionId());
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  @Test
  @DisplayName(
      "AC-WG-6: concurrent WAGER + SelfExclusion has zero deadlocks and linearizable outcome")
  void concurrentWagerAndSelfExclusion() throws Exception {
    for (int i = 0; i < 10; i++) {
      Player player = savePlayer("100.00");
      String identityHash =
          identityHashService.computeHash(
              player.getFirstName(),
              player.getLastName(),
              player.getDateOfBirth(),
              player.getPostcode());
      ExecutorService pool = Executors.newFixedThreadPool(2);
      CyclicBarrier barrier = new CyclicBarrier(2);
      try {
        Future<String> wagerFuture =
            pool.submit(() -> {
              barrier.await(10, TimeUnit.SECONDS);
              try {
                walletService.debitGameWager(
                    player.getId(),
                    "wager:race-key-01",
                    new BigDecimal("5.00"),
                    "round-race",
                    "classic-3reel",
                    "slot-engine");
                return "OK";
              } catch (CasinoException ex) {
                return ex.getErrorCode();
              }
            });
        Future<?> exclusionFuture =
            pool.submit(() -> {
              barrier.await(10, TimeUnit.SECONDS);
              return selfExclusionTransactionService.activateSelfExclusion(
                  player.getId(), identityHash, SelfExclusionDuration.ONE_YEAR, "corr-race");
            });
        String outcome = wagerFuture.get(30, TimeUnit.SECONDS);
        exclusionFuture.get(30, TimeUnit.SECONDS);
        assertThat(outcome).isIn("OK", "SELF_EXCLUDED");
        assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
            .isEqualTo(PlayerStatus.SELF_EXCLUDED);
        BigDecimal balance =
            walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance();
        long wagerRows =
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getType() == TransactionType.WAGER)
                .count();
        if ("OK".equals(outcome)) {
          assertThat(balance).isEqualByComparingTo("95.00");
          assertThat(wagerRows).isEqualTo(1);
        } else {
          assertThat(balance).isEqualByComparingTo("100.00");
          assertThat(wagerRows).isZero();
        }
      } finally {
        pool.shutdownNow();
      }
      clean();
    }
  }

  @Test
  @DisplayName("Concurrent duplicate PAYOUT with same and different Idempotency-Keys credits once")
  void concurrentPayoutsCreditOnce() throws Exception {
    Player player = savePlayer("100.00");
    walletService.debitGameWager(
        player.getId(),
        "wager:round-p",
        new BigDecimal("5.00"),
        "round-p",
        "classic-3reel",
        "slot-engine");

    List<WalletTransactionResponse> sameKey =
        runConcurrent(
            2,
            index ->
                () ->
                    walletService.creditGamePayout(
                        player.getId(),
                        "payout:same-key-01",
                        new BigDecimal("10.00"),
                        "round-p",
                        "classic-3reel",
                        "slot-engine"));
    assertThat(sameKey).hasSize(2);
    assertThat(sameKey.get(0).transactionId()).isEqualTo(sameKey.get(1).transactionId());
    assertThat(
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getType() == TransactionType.PAYOUT)
                .count())
        .isEqualTo(1);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("105.00");

    Player player2 = savePlayer("100.00");
    walletService.debitGameWager(
        player2.getId(),
        "wager:round-p2",
        new BigDecimal("5.00"),
        "round-p2",
        "classic-3reel",
        "slot-engine");
    List<WalletTransactionResponse> diffKey =
        runConcurrentWithPlayer(
            player2,
            2,
            index ->
                () ->
                    walletService.creditGamePayout(
                        player2.getId(),
                        "payout:diff-key-0" + index,
                        new BigDecimal("10.00"),
                        "round-p2",
                        "classic-3reel",
                        "slot-engine"));
    assertThat(diffKey).hasSize(2);
    assertThat(diffKey.get(0).transactionId()).isEqualTo(diffKey.get(1).transactionId());
    assertThat(walletRepository.findByPlayerId(player2.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("105.00");
  }

  @Test
  @DisplayName(
      "Mixed concurrent WAGER/PAYOUT/REFUND/DEPOSIT/SelfExclusion has zero deadlocks and balance parity")
  void mixedConcurrentWorkloadHasZeroDeadlocksAndBalanceParity() throws Exception {
    Player wagerPlayer = savePlayer("100.00");
    Player payoutPlayer = savePlayer("100.00");
    walletService.debitGameWager(
        payoutPlayer.getId(),
        "wager:mixed-p",
        new BigDecimal("5.00"),
        "round-mixed-p",
        "classic-3reel",
        "slot-engine");
    Player refundPlayer = savePlayer("100.00");
    walletService.debitGameWager(
        refundPlayer.getId(),
        "wager:mixed-r",
        new BigDecimal("5.00"),
        "round-mixed-r",
        "classic-3reel",
        "slot-engine");
    Player depositPlayer = savePlayer("100.00");
    Player exclusionPlayer = savePlayer("100.00");
    String identityHash =
        identityHashService.computeHash(
            exclusionPlayer.getFirstName(),
            exclusionPlayer.getLastName(),
            exclusionPlayer.getDateOfBirth(),
            exclusionPlayer.getPostcode());

    ExecutorService pool = Executors.newFixedThreadPool(5);
    CyclicBarrier barrier = new CyclicBarrier(5);
    try {
      List<Future<?>> futures = new ArrayList<>();
      futures.add(
          pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return walletService.debitGameWager(
                wagerPlayer.getId(),
                "wager:mixed-w",
                new BigDecimal("5.00"),
                "round-mixed-w",
                "classic-3reel",
                "slot-engine");
          }));
      futures.add(
          pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return walletService.creditGamePayout(
                payoutPlayer.getId(),
                "payout:mixed-p",
                new BigDecimal("10.00"),
                "round-mixed-p",
                "classic-3reel",
                "slot-engine");
          }));
      futures.add(
          pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return walletService.refundGameWager(
                refundPlayer.getId(),
                "refund:mixed-r",
                new BigDecimal("5.00"),
                "round-mixed-r",
                "classic-3reel",
                RefundReason.VOID,
                "slot-engine");
          }));
      futures.add(
          pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return walletService.deposit(
                depositPlayer.getId(), "deposit:mixed-01", new BigDecimal("10.00"));
          }));
      futures.add(
          pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return selfExclusionTransactionService.activateSelfExclusion(
                exclusionPlayer.getId(),
                identityHash,
                SelfExclusionDuration.ONE_YEAR,
                "corr-mixed");
          }));
      for (Future<?> f : futures) {
        f.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(walletRepository.findByPlayerId(wagerPlayer.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
    assertThat(walletRepository.findByPlayerId(payoutPlayer.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("105.00");
    assertThat(walletRepository.findByPlayerId(refundPlayer.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
    assertThat(walletRepository.findByPlayerId(depositPlayer.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("110.00");
    assertThat(playerRepository.findById(exclusionPlayer.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);
    for (Player player :
        List.of(wagerPlayer, payoutPlayer, refundPlayer, depositPlayer, exclusionPlayer)) {
      Wallet wallet = walletRepository.findByPlayerId(player.getId()).orElseThrow();
      List<LedgerEntry> entries =
          ledgerEntryRepository.findAll().stream()
              .filter(entry -> entry.getWalletId().equals(wallet.getId()))
              .toList();
      BigDecimal deltas =
          entries.stream()
              .map(entry ->
                  switch (entry.getType()) {
                    case DEPOSIT, PAYOUT, REFUND -> entry.getAmount();
                    case WITHDRAWAL, WAGER -> entry.getAmount().negate();
                  })
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("100.00").add(deltas));
    }
  }

  private List<WalletTransactionResponse> runConcurrent(
      int threads, java.util.function.IntFunction<Callable<WalletTransactionResponse>> taskFactory)
      throws Exception {
    return runConcurrentWithPlayer(null, threads, taskFactory);
  }

  private List<WalletTransactionResponse> runConcurrentWithPlayer(
      @org.jspecify.annotations.Nullable Player ignored,
      int threads,
      java.util.function.IntFunction<Callable<WalletTransactionResponse>> taskFactory)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<WalletTransactionResponse>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        Callable<WalletTransactionResponse> task = taskFactory.apply(i);
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
              return task.call();
            }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      List<WalletTransactionResponse> results = new ArrayList<>();
      for (Future<WalletTransactionResponse> future : futures) {
        results.add(future.get(30, TimeUnit.SECONDS));
      }
      return results;
    } finally {
      pool.shutdownNow();
    }
  }

  private Player savePlayer(String balance) {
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
                "conc-" + id + "@example.com",
                "conc_" + id.toString().substring(0, 8),
                "$2a$10$hash",
                PlayerStatus.ACTIVE,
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

  private void clean() {
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    complianceAuditLogRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    playerRepository.deleteAll();
  }
}
