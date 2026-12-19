package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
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
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=5000", "casino.rate-limit.enabled=false"})
@ActiveProfiles("dev")
@Testcontainers
@Import(InternalWalletTestSupport.ClockConfig.class)
@DisplayName("Wallet Withdrawal Concurrency Integration Tests (AC-WAL-4, AC-WAL-9)")
class WalletWithdrawalConcurrencyIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private WalletService walletService;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-WAL-4: two concurrent 80.00 withdrawals on 100.00 yield exactly one 200 and one 422"
          + " across 50 iterations, never overdrawing")
  void concurrentWithdrawalsNeverOverdrawAcross50Iterations() throws Exception {
    for (int i = 0; i < 50; i++) {
      Player player = savePlayer("conc" + i + "@example.com", "conc_user_" + i);
      Wallet wallet = saveWallet(player.getId(), new BigDecimal("100.00"));
      long markersBefore = idempotencyRecordRepository.count();

      ExecutorService pool = Executors.newFixedThreadPool(2);
      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      try {
        Future<Outcome> first =
            pool.submit(() -> attemptWithdraw(player.getId(), "conc-key-00001", ready, start));
        Future<Outcome> second =
            pool.submit(() -> attemptWithdraw(player.getId(), "conc-key-00002", ready, start));
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        List<Outcome> outcomes =
            List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));

        assertThat(outcomes)
            .as("iteration %d", i)
            .extracting(Outcome::status)
            .containsExactlyInAnyOrder("OK", "INSUFFICIENT_FUNDS");
        Outcome success =
            outcomes.stream().filter(o -> "OK".equals(o.status())).findFirst().orElseThrow();
        assertThat(success.balanceAfter()).as("iteration %d", i).isEqualByComparingTo("20.00");
        assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
            .as("iteration %d", i)
            .isEqualByComparingTo("20.00");

        List<LedgerEntry> entries =
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getWalletId().equals(wallet.getId()))
                .toList();
        assertThat(entries).as("iteration %d", i).hasSize(1);
        LedgerEntry entry = entries.getFirst();
        assertThat(entry.getType()).isEqualTo(TransactionType.WITHDRAWAL);
        assertThat(entry.getAmount()).isEqualByComparingTo("80.00");
        assertThat(entry.getBalanceAfter()).isEqualByComparingTo("20.00");
        assertThat(idempotencyRecordRepository.count())
            .as("iteration %d", i)
            .isEqualTo(markersBefore + 1);
      } finally {
        pool.shutdownNow();
      }
    }
  }

  @Test
  @DisplayName(
      "AC-WAL-9: concurrent identical withdrawal key+payload applies once; both get the same"
          + " transaction")
  void concurrentIdenticalWithdrawalKeyAppliesOnce() throws Exception {
    Player player = savePlayer("samekey@example.com", "samekey_user");
    Wallet wallet = saveWallet(player.getId(), new BigDecimal("100.00"));

    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<WalletTransactionResponse> first =
          pool.submit(() -> {
            ready.countDown();
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            return walletService.withdraw(
                player.getId(), "same-key-00001", new BigDecimal("50.00"));
          });
      Future<WalletTransactionResponse> second =
          pool.submit(() -> {
            ready.countDown();
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            return walletService.withdraw(
                player.getId(), "same-key-00001", new BigDecimal("50.00"));
          });
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      List<WalletTransactionResponse> results =
          List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));

      assertThat(results).hasSize(2);
      assertThat(results.get(0).transactionId()).isEqualTo(results.get(1).transactionId());
      assertThat(results.get(0)).isEqualTo(results.get(1));
      assertThat(results.get(0).type()).isEqualTo(TransactionType.WITHDRAWAL);
      assertThat(results.get(0).balanceAfter()).isEqualByComparingTo("50.00");
      assertThat(
              ledgerEntryRepository.findAll().stream()
                  .filter(entry -> entry.getWalletId().equals(wallet.getId()))
                  .count())
          .isEqualTo(1);
      assertThat(idempotencyRecordRepository.count()).isEqualTo(1);
      assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
          .isEqualByComparingTo("50.00");
    } finally {
      pool.shutdownNow();
    }
  }

  private Outcome attemptWithdraw(
      UUID playerId, String key, CountDownLatch ready, CountDownLatch start) throws Exception {
    ready.countDown();
    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
    try {
      WalletTransactionResponse response =
          walletService.withdraw(playerId, key, new BigDecimal("80.00"));
      return new Outcome("OK", response.balanceAfter());
    } catch (CasinoException ex) {
      assertThat(ex.getStatus().value()).isEqualTo(422);
      return new Outcome(ex.getErrorCode(), null);
    }
  }

  private Player savePlayer(String email, String username) {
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
            PlayerStatus.ACTIVE,
            clock.instant());
    return playerRepository.saveAndFlush(player);
  }

  private Wallet saveWallet(UUID playerId, BigDecimal balance) {
    return walletRepository.saveAndFlush(
        new Wallet(UUID.randomUUID(), playerId, balance, Wallet.CURRENCY_PLAY, clock.instant()));
  }

  private record Outcome(String status, @Nullable BigDecimal balanceAfter) {}
}
