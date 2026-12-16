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
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Clock;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Separate context with a long lock timeout: the holder flips ACTIVE->SELF_EXCLUDED under the
// players row lock and commits while the deposit waits on that lock, proving the in-transaction
// status re-check (PR #35 Tier-2 guardrail) blocks the credit with 403 and no ledger/marker.
@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=10000", "casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Wallet Deposit Exclusion Race Integration Tests (AC-WAL-8, in-tx re-check)")
class WalletDepositExclusionRaceIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private JwtService jwtService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "Status flips to SELF_EXCLUDED while deposit waits on players lock: in-tx re-check"
          + " blocks credit with 403, rollback leaves no ledger/marker")
  void flipDuringDepositBlockedByInTxRecheck() throws Exception {
    Player player = savePlayer("race@example.com", "race_user");
    walletRepository.saveAndFlush(
        new Wallet(
            UUID.randomUUID(),
            player.getId(),
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            clock.instant()));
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
                // Hold the flipped-but-uncommitted row briefly so the deposit (already past the
                // JWT filter's ACTIVE check) blocks on the players lock, then commit the flip.
                Thread.sleep(1500);
              } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
              }
            }));
    try {
      assertThat(holdingLock.await(10, TimeUnit.SECONDS)).isTrue();

      mockMvc
          .perform(
              post("/v1/wallets/me/deposits")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", "race-key-00001")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":250.00}"))
          .andExpect(status().isForbidden())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(
              header()
                  .string(
                      HttpHeaders.SET_COOKIE,
                      containsString(
                          com.gnovoab.casino.shared.security.RefreshCookieSupport.COOKIE_NAME
                              + "=")))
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
}
