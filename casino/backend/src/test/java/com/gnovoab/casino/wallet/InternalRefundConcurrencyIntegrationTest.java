package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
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
@DisplayName("Internal REFUND Deterministic Concurrency Tests (ADR-007 D2/D5)")
class InternalRefundConcurrencyIntegrationTest {

  private static final String GAME_ID = "virtual-football";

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
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    clean();
  }

  @Test
  @DisplayName("Concurrent duplicate REFUND same/different Idempotency-Keys credit once with 200")
  void concurrentRefundsCreditOnce() throws Exception {
    Player player = savePlayer("100.00");
    walletService.debitGameWager(
        player.getId(),
        "wager:round-r1",
        new BigDecimal("5.00"),
        "round-r1",
        GAME_ID,
        "slot-engine");
    List<WalletTransactionResponse> sameKey =
        runConcurrent(
            2,
            index ->
                () ->
                    walletService.refundGameWager(
                        player.getId(),
                        "refund:same-key-01",
                        new BigDecimal("5.00"),
                        "round-r1",
                        GAME_ID,
                        RefundReason.VOID,
                        "slot-engine"));
    assertThat(sameKey).hasSize(2);
    assertThat(sameKey.get(0).transactionId()).isEqualTo(sameKey.get(1).transactionId());
    assertThat(
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getType() == TransactionType.REFUND)
                .count())
        .isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(2);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");

    Player player2 = savePlayer("100.00");
    walletService.debitGameWager(
        player2.getId(),
        "wager:round-r2",
        new BigDecimal("5.00"),
        "round-r2",
        GAME_ID,
        "slot-engine");
    List<WalletTransactionResponse> differentKeys =
        runConcurrent(
            2,
            index ->
                () ->
                    walletService.refundGameWager(
                        player2.getId(),
                        "refund:diff-key-0" + index,
                        new BigDecimal("5.00"),
                        "round-r2",
                        GAME_ID,
                        RefundReason.REJECTED_WAGER,
                        "slot-engine"));
    assertThat(differentKeys).hasSize(2);
    assertThat(differentKeys.get(0).transactionId())
        .isEqualTo(differentKeys.get(1).transactionId());
    assertThat(
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getType() == TransactionType.REFUND)
                .count())
        .isEqualTo(2);
    assertThat(walletRepository.findByPlayerId(player2.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
  }

  @Test
  @DisplayName(
      "Concurrent PAYOUT vs REFUND settles exactly one and loser gets 409 SETTLEMENT_CONFLICT")
  void concurrentPayoutVsRefundExactlyOneWins() throws Exception {
    for (int i = 0; i < 10; i++) {
      Player player = savePlayer("100.00");
      String ref = "round-race-" + i;
      walletService.debitGameWager(
          player.getId(), "wager:" + ref, new BigDecimal("5.00"), ref, GAME_ID, "slot-engine");

      ExecutorService pool = Executors.newFixedThreadPool(2);
      CyclicBarrier barrier = new CyclicBarrier(2);
      try {
        Future<String> payoutFuture =
            pool.submit(() -> {
              barrier.await(10, TimeUnit.SECONDS);
              try {
                walletService.creditGamePayout(
                    player.getId(),
                    "payout:" + ref,
                    new BigDecimal("10.00"),
                    ref,
                    GAME_ID,
                    "slot-engine");
                return "OK";
              } catch (CasinoException ex) {
                return ex.getErrorCode();
              } catch (RuntimeException ex) {
                return "ERROR:" + ex.getClass().getSimpleName();
              }
            });
        Future<String> refundFuture =
            pool.submit(() -> {
              barrier.await(10, TimeUnit.SECONDS);
              try {
                walletService.refundGameWager(
                    player.getId(),
                    "refund:" + ref,
                    new BigDecimal("5.00"),
                    ref,
                    GAME_ID,
                    RefundReason.VOID,
                    "slot-engine");
                return "OK";
              } catch (CasinoException ex) {
                return ex.getErrorCode();
              } catch (RuntimeException ex) {
                return "ERROR:" + ex.getClass().getSimpleName();
              }
            });
        String payoutOutcome = payoutFuture.get(30, TimeUnit.SECONDS);
        String refundOutcome = refundFuture.get(30, TimeUnit.SECONDS);
        assertThat(List.of(payoutOutcome, refundOutcome))
            .containsExactlyInAnyOrder("OK", "SETTLEMENT_CONFLICT");
        Wallet wallet = walletRepository.findByPlayerId(player.getId()).orElseThrow();
        List<LedgerEntry> entries =
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getWalletId().equals(wallet.getId()))
                .toList();
        assertThat(entries)
            .filteredOn(entry ->
                entry.getType() == TransactionType.PAYOUT
                    || entry.getType() == TransactionType.REFUND)
            .hasSize(1);
        if ("OK".equals(payoutOutcome)) {
          assertThat(wallet.getBalance()).isEqualByComparingTo("105.00");
          assertThat(entries)
              .extracting(LedgerEntry::getType)
              .containsExactlyInAnyOrder(TransactionType.WAGER, TransactionType.PAYOUT);
        } else {
          assertThat(wallet.getBalance()).isEqualByComparingTo("100.00");
          assertThat(entries)
              .extracting(LedgerEntry::getType)
              .containsExactlyInAnyOrder(TransactionType.WAGER, TransactionType.REFUND);
        }
      } finally {
        pool.shutdownNow();
      }
      clean();
    }
  }

  private List<WalletTransactionResponse> runConcurrent(
      int threads, java.util.function.IntFunction<Callable<WalletTransactionResponse>> taskFactory)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CyclicBarrier barrier = new CyclicBarrier(threads);
    try {
      List<Future<WalletTransactionResponse>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        Callable<WalletTransactionResponse> task = taskFactory.apply(i);
        futures.add(
            pool.submit(() -> {
              barrier.await(10, TimeUnit.SECONDS);
              return task.call();
            }));
      }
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
                "refund-conc-" + id + "@example.com",
                "refund_conc_" + id.toString().substring(0, 8),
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
    playerRepository.deleteAll();
  }
}
