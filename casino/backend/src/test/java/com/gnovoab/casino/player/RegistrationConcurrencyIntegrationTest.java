package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.IdentityHashAdvisoryLock;
import com.gnovoab.casino.player.service.RegistrationService;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import com.gnovoab.casino.wallet.service.WalletProvisioningPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@ActiveProfiles("dev")
@Testcontainers
@Import(RegistrationConcurrencyIntegrationTest.GamstopGateTestConfig.class)
@DisplayName("Player Registration Concurrency Integration Tests (AC-REG-4b & TOCTOU)")
class RegistrationConcurrencyIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private RegistrationService registrationService;
  @Autowired private IdentityHashAdvisoryLock identityHashAdvisoryLock;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private IdentityHashService identityHashService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;
  @Autowired private GamstopGate gamstopGate;
  @Autowired private WalletProvisioningGate walletProvisioningGate;

  @BeforeEach
  void setUp() {
    gamstopGate.clear();
    walletProvisioningGate.clear();
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @AfterEach
  void tearDown() {
    gamstopGate.clear();
    walletProvisioningGate.clear();
  }

  @Test
  @DisplayName(
      "AC-REG-4b: 8 concurrent registrations with identical email allow exactly 1 winner and return"
          + " 409 for the rest")
  void concurrentRegistrationsWithSameEmailAllowSingleWinner() throws Exception {
    int threads = 8;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    ConcurrentLinkedQueue<PlayerProfileResponse> winners = new ConcurrentLinkedQueue<>();
    AtomicInteger conflicts = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        int idx = i;
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                RegisterPlayerRequest req =
                    new RegisterPlayerRequest(
                        "Jane",
                        "Doe",
                        LocalDate.of(1992, 5, 14),
                        "10 Downing Street",
                        "London",
                        "SW1A 2AA",
                        "GB",
                        "race-email@example.com",
                        "race_user_" + idx,
                        "StrongPass123!");
                winners.add(registrationService.register(req));
              } catch (CasinoException ex) {
                if (ex.getStatus() == HttpStatus.CONFLICT
                    && "PLAYER_ALREADY_EXISTS".equals(ex.getErrorCode())) {
                  conflicts.incrementAndGet();
                } else {
                  unexpected.add(ex);
                }
              } catch (Throwable t) {
                unexpected.add(t);
              }
            }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<?> f : futures) {
        f.get(30, TimeUnit.SECONDS);
      }
    }

    assertThat(unexpected).isEmpty();
    assertThat(winners).hasSize(1);
    assertThat(conflicts.get()).isEqualTo(threads - 1);
    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "TOCTOU: Internal self-exclusion committed while GAMSTOP is in flight aborts registration"
          + " with 403 and no player/wallet")
  void concurrentSelfExclusionDuringGamstopAbortsRegistration() throws Exception {
    Instant now = clock.instant();
    Player existing =
        playerRepository.save(
            new Player(
                UUID.randomUUID(),
                "Existing",
                "Player",
                LocalDate.of(1990, 6, 15),
                "2 High Street",
                "London",
                "W1A 1AA",
                "GB",
                "existing-holder@example.com",
                "existing_holder",
                Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
                PlayerStatus.ACTIVE,
                now.minusSeconds(3600)));

    CountDownLatch enteredGamstop = new CountDownLatch(1);
    CountDownLatch releaseGamstop = new CountDownLatch(1);
    String targetEmail = "toctou-reg@example.com";

    gamstopGate.arm(req -> {
      if (targetEmail.equalsIgnoreCase(req.email())) {
        enteredGamstop.countDown();
        try {
          if (!releaseGamstop.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for GAMSTOP latch release");
          }
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while paused in GAMSTOP gate", ex);
        }
      }
    });

    RegisterPlayerRequest request =
        new RegisterPlayerRequest(
            "Existing",
            "Player",
            LocalDate.of(1990, 6, 15),
            "2 High Street",
            "London",
            "W1A 1AA",
            "GB",
            targetEmail,
            "toctou_new_user",
            "StrongPass123!");

    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<Throwable> outcome =
          pool.submit(() -> {
            try {
              registrationService.register(request);
              return new AssertionError("Expected 403 SELF_EXCLUDED, but registration succeeded");
            } catch (Throwable t) {
              return t;
            }
          });

      assertThat(enteredGamstop.await(10, TimeUnit.SECONDS)).isTrue();
      // Insert active self-exclusion for the same identity while GAMSTOP call is in flight
      String identityHash =
          identityHashService.computeHash(
              "Existing", "Player", LocalDate.of(1990, 6, 15), "W1A 1AA");
      selfExclusionRepository.save(
          new SelfExclusion(
              UUID.randomUUID(),
              existing.getId(),
              "existing-holder@example.com",
              identityHash,
              "SIX_MONTHS",
              now,
              now.plusSeconds(86_400),
              true,
              now));
      releaseGamstop.countDown();

      Throwable thrown = outcome.get(15, TimeUnit.SECONDS);
      assertThat(thrown)
          .isInstanceOf(CasinoException.class)
          .satisfies(ex -> {
            CasinoException ce = (CasinoException) ex;
            assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          });
    } finally {
      gamstopGate.clear();
    }

    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "Advisory lock requires an active DB transaction (Propagation.MANDATORY) so it always"
          + " releases on commit or rollback")
  void advisoryLockOutsideTransactionThrowsIllegalTransactionState() {
    assertThatThrownBy(() -> identityHashAdvisoryLock.acquireForTransaction("some-identity-hash"))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  @DisplayName(
      "Advisory lock serializes registration behind a concurrent self-exclusion transaction for the"
          + " same identity hash")
  void advisoryLockSerializesRegistrationBehindConcurrentSelfExclusion() throws Exception {
    Instant now = clock.instant();
    Player holder =
        playerRepository.save(
            new Player(
                UUID.randomUUID(),
                "Lock",
                "Race",
                LocalDate.of(1991, 4, 4),
                "4 Fleet Street",
                "London",
                "EC1A 1BB",
                "GB",
                "lock-holder@example.com",
                "lock_holder",
                Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
                PlayerStatus.ACTIVE,
                now.minusSeconds(3600)));

    String identityHash =
        identityHashService.computeHash("Lock", "Race", LocalDate.of(1991, 4, 4), "EC1A 1BB");
    CountDownLatch lockHeld = new CountDownLatch(1);
    CountDownLatch releaseExclusionTx = new CountDownLatch(1);

    RegisterPlayerRequest competingRegistration =
        new RegisterPlayerRequest(
            "Lock",
            "Race",
            LocalDate.of(1991, 4, 4),
            "4 Fleet Street",
            "London",
            "EC1A 1BB",
            "GB",
            "lock-competing@example.com",
            "lock_competing",
            "StrongPass123!");

    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      Future<?> exclusionFuture =
          pool.submit(() ->
              transactionTemplate.executeWithoutResult(status -> {
                identityHashAdvisoryLock.acquireForTransaction(identityHash);
                lockHeld.countDown();
                awaitLatch(releaseExclusionTx);
                selfExclusionRepository.saveAndFlush(
                    new SelfExclusion(
                        UUID.randomUUID(),
                        holder.getId(),
                        "lock-holder@example.com",
                        identityHash,
                        "SIX_MONTHS",
                        now,
                        now.plusSeconds(86_400),
                        true,
                        now));
              }));

      try {
        assertThat(lockHeld.await(10, TimeUnit.SECONDS)).isTrue();

        Future<Throwable> registrationOutcome =
            pool.submit(() -> {
              try {
                registrationService.register(competingRegistration);
                return new AssertionError("Expected 403 SELF_EXCLUDED, but registration succeeded");
              } catch (Throwable t) {
                return t;
              }
            });

        // Wait deterministically until PostgreSQL confirms the registration transaction is blocked
        // waiting on pg_advisory_xact_lock.
        awaitAdvisoryLockWaiter();
        assertThat(registrationOutcome.isDone()).isFalse();

        // Commit the self-exclusion transaction; the registration now acquires the lock, re-checks
        // self_exclusions, and aborts without creating a player or wallet.
        releaseExclusionTx.countDown();
        exclusionFuture.get(15, TimeUnit.SECONDS);

        Throwable thrown = registrationOutcome.get(15, TimeUnit.SECONDS);
        assertThat(thrown)
            .isInstanceOf(CasinoException.class)
            .satisfies(ex -> {
              CasinoException ce = (CasinoException) ex;
              assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
              assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
            });
      } finally {
        releaseExclusionTx.countDown();
      }
    }

    assertThat(playerRepository.count()).isEqualTo(1);
    assertThat(walletRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "Advisory lock serializes two real registrations sharing an identity hash so the second"
          + " waits until the first commits")
  void advisoryLockSerializesTwoRegistrationsWithSameIdentityHash() throws Exception {
    CountDownLatch firstInsideCommit = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);

    RegisterPlayerRequest firstRegistration =
        new RegisterPlayerRequest(
            "Serial",
            "User",
            LocalDate.of(1993, 8, 8),
            "8 Southwark Street",
            "London",
            "SE1 9SG",
            "GB",
            "serial-first@example.com",
            "serial_first",
            "StrongPass123!");
    RegisterPlayerRequest secondRegistration =
        new RegisterPlayerRequest(
            "Serial",
            "User",
            LocalDate.of(1993, 8, 8),
            "8 Southwark Street",
            "London",
            "SE1 9SG",
            "GB",
            "serial-second@example.com",
            "serial_second",
            "StrongPass123!");

    // Pause only the first registration while it holds pg_advisory_xact_lock inside
    // commitRegistration.
    walletProvisioningGate.armOnce(() -> {
      firstInsideCommit.countDown();
      awaitLatch(releaseFirst);
    });

    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      Future<PlayerProfileResponse> firstFuture =
          pool.submit(() -> registrationService.register(firstRegistration));

      try {
        assertThat(firstInsideCommit.await(10, TimeUnit.SECONDS)).isTrue();

        Future<PlayerProfileResponse> secondFuture =
            pool.submit(() -> registrationService.register(secondRegistration));

        awaitAdvisoryLockWaiter();
        assertThat(secondFuture.isDone()).isFalse();

        releaseFirst.countDown();

        PlayerProfileResponse firstCreated = firstFuture.get(15, TimeUnit.SECONDS);
        PlayerProfileResponse secondCreated = secondFuture.get(15, TimeUnit.SECONDS);
        assertThat(firstCreated.email()).isEqualTo("serial-first@example.com");
        assertThat(firstCreated.status()).isEqualTo(PlayerStatus.ACTIVE);
        assertThat(secondCreated.email()).isEqualTo("serial-second@example.com");
        assertThat(secondCreated.status()).isEqualTo(PlayerStatus.ACTIVE);
      } finally {
        releaseFirst.countDown();
        walletProvisioningGate.clear();
      }
    }

    assertThat(playerRepository.count()).isEqualTo(2);
    assertThat(walletRepository.count()).isEqualTo(2);
  }

  private void awaitAdvisoryLockWaiter() {
    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadlineNanos) {
      Integer waiters =
          jdbcTemplate.queryForObject(
              "SELECT COUNT(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted",
              Integer.class);
      if (waiters != null && waiters > 0) {
        return;
      }
      try {
        Thread.sleep(10);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new AssertionError(
            "Interrupted while waiting for PostgreSQL advisory lock waiter", ex);
      }
    }
    throw new AssertionError("Timed out waiting for PostgreSQL advisory lock waiter in pg_locks");
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Timed out waiting for latch release");
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for latch", ex);
    }
  }

  static final class GamstopGate {

    private final AtomicReference<@org.jspecify.annotations.Nullable Consumer<GamstopCheckRequest>>
        hook = new AtomicReference<>();

    void arm(Consumer<GamstopCheckRequest> onCheck) {
      hook.set(onCheck);
    }

    void clear() {
      hook.set(null);
    }

    void beforeCheck(GamstopCheckRequest request) {
      Consumer<GamstopCheckRequest> current = hook.get();
      if (current != null) {
        current.accept(request);
      }
    }
  }

  static final class WalletProvisioningGate {

    private final AtomicReference<@org.jspecify.annotations.Nullable Runnable> oneShotHook =
        new AtomicReference<>();

    void armOnce(Runnable onProvision) {
      oneShotHook.set(onProvision);
    }

    void clear() {
      oneShotHook.set(null);
    }

    void onProvision() {
      Runnable current = oneShotHook.getAndSet(null);
      if (current != null) {
        current.run();
      }
    }
  }

  @TestConfiguration
  static class GamstopGateTestConfig {

    @Bean
    GamstopGate gamstopGate() {
      return new GamstopGate();
    }

    @Bean
    WalletProvisioningGate walletProvisioningGate() {
      return new WalletProvisioningGate();
    }

    @Bean
    static BeanPostProcessor gamstopPortGateWrapper(
        GamstopGate gate, WalletProvisioningGate walletGate) {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName)
            throws BeansException {
          if (bean instanceof GamstopPort delegate && !(bean instanceof GatedGamstopPort)) {
            return new GatedGamstopPort(delegate, gate);
          }
          if (bean instanceof WalletProvisioningPort delegate
              && !(bean instanceof GatedWalletProvisioningPort)) {
            return new GatedWalletProvisioningPort(delegate, walletGate);
          }
          return bean;
        }
      };
    }

    private record GatedGamstopPort(GamstopPort delegate, GamstopGate gate) implements GamstopPort {
      @Override
      public GamstopOutcome check(GamstopCheckRequest request) {
        gate.beforeCheck(request);
        return delegate.check(request);
      }
    }

    private record GatedWalletProvisioningPort(
        WalletProvisioningPort delegate, WalletProvisioningGate gate)
        implements WalletProvisioningPort {
      @Override
      public UUID provisionWallet(UUID playerId) {
        gate.onProvision();
        return delegate.provisionWallet(playerId);
      }
    }
  }
}
