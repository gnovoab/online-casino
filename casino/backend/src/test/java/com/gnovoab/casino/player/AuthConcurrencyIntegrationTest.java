package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.player.service.AuthTransactionService;
import com.gnovoab.casino.shared.error.CasinoException;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@ActiveProfiles("dev")
@Testcontainers
@Import(AuthConcurrencyIntegrationTest.GamstopGateTestConfig.class)
@DisplayName("Player Login & Session Concurrency Integration Tests (C1, C3, C4, Lock Ordering)")
class AuthConcurrencyIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private AuthService authService;
  @Autowired private AuthTransactionService txService;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;
  @Autowired private GamstopGate gamstopGate;

  @BeforeEach
  void setUp() {
    gamstopGate.clear();
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @AfterEach
  void tearDown() {
    gamstopGate.clear();
  }

  @Test
  @DisplayName(
      "C1: 20 concurrent wrong-password logins permit at most 5 attempts and lock the remaining 15")
  void concurrentWrongPasswordsEnforceExactFiveAttemptThreshold() throws Exception {
    Player player =
        savePlayer("burst@example.com", "burst_player", "StrongPass123!", PlayerStatus.ACTIVE);

    int threads = 20;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger unauthorizedCount = new AtomicInteger();
    AtomicInteger lockedCount = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                authService.login(new LoginRequest("burst_player", "WrongPass123!"));
                unexpected.add(new AssertionError("Expected login failure, got 200 OK"));
              } catch (CasinoException ex) {
                if (ex.getStatus() == HttpStatus.UNAUTHORIZED
                    && "INVALID_CREDENTIALS".equals(ex.getErrorCode())) {
                  unauthorizedCount.incrementAndGet();
                } else if (ex.getStatus() == HttpStatus.LOCKED
                    && "ACCOUNT_LOCKED".equals(ex.getErrorCode())
                    && ex.getRetryAfterSeconds() != null
                    && ex.getRetryAfterSeconds() > 0) {
                  lockedCount.incrementAndGet();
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
    assertThat(unauthorizedCount.get()).isEqualTo(AuthTransactionService.MAX_FAILED_ATTEMPTS);
    assertThat(lockedCount.get()).isEqualTo(threads - AuthTransactionService.MAX_FAILED_ATTEMPTS);

    Player persisted = playerRepository.findById(player.getId()).orElseThrow();
    assertThat(persisted.getFailedLoginAttempts())
        .isEqualTo(AuthTransactionService.MAX_FAILED_ATTEMPTS);
    assertThat(persisted.getLockedUntil()).isNotNull();

    // Even the valid password is now rejected with 423 while locked.
    assertThatThrownBy(() -> authService.login(new LoginRequest("burst_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getStatus()).isEqualTo(HttpStatus.LOCKED));
  }

  @Test
  @DisplayName(
      "C3: 10 concurrent refreshes of the same token allow exactly 1 winner and revoke all on reuse")
  void concurrentRefreshTokenRotationAllowsSingleWinnerAndRevokesAllOnReuse() throws Exception {
    Player player =
        savePlayer("refrace@example.com", "refrace_player", "StrongPass123!", PlayerStatus.ACTIVE);
    AuthService.AuthSessionResult initial =
        authService.login(new LoginRequest("refrace_player", "StrongPass123!"));
    String r1 = initial.refreshToken();

    int threads = 10;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    ConcurrentLinkedQueue<AuthService.AuthSessionResult> winners = new ConcurrentLinkedQueue<>();
    AtomicInteger reuseRejected = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                winners.add(authService.refresh(r1));
              } catch (CasinoException ex) {
                if (ex.getStatus() == HttpStatus.UNAUTHORIZED
                    && "INVALID_REFRESH_TOKEN".equals(ex.getErrorCode())) {
                  reuseRejected.incrementAndGet();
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
    assertThat(reuseRejected.get()).isEqualTo(threads - 1);

    // The losing replays triggered reuse detection after the winner committed, revoking R2 too.
    List<RefreshToken> allTokens = refreshTokenRepository.findAllByPlayerId(player.getId());
    assertThat(allTokens).hasSize(2).allMatch(RefreshToken::isRevoked);

    String r2 = Objects.requireNonNull(winners.peek()).refreshToken();
    assertThatThrownBy(() -> authService.refresh(r2))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex ->
            assertThat(((CasinoException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
  }

  @Test
  @DisplayName(
      "C4: Self-exclusion committed while GAMSTOP check is in flight blocks token issuance (403)")
  void concurrentSelfExclusionDuringGamstopCallBlocksSessionIssuance() throws Exception {
    // Variant A: concurrent status transition to SELF_EXCLUDED while GAMSTOP is in flight.
    Player playerA =
        savePlayer("midlogin-a@example.com", "midlogin_a", "StrongPass123!", PlayerStatus.ACTIVE);
    assertConcurrentExclusionAbortsLogin(
        playerA,
        "midlogin_a",
        () ->
            txService.transitionToSelfExcludedAndRevokeTokens(
                playerA.getId(),
                "corr-concurrent-se",
                ComplianceCheckType.INTERNAL_SELF_EXCLUSION,
                ComplianceOutcome.EXCLUDED));

    // Variant B: concurrent active self_exclusions row inserted while status is still ACTIVE.
    Player playerB =
        savePlayer("midlogin-b@example.com", "midlogin_b", "StrongPass123!", PlayerStatus.ACTIVE);
    assertConcurrentExclusionAbortsLogin(
        playerB,
        "midlogin_b",
        () -> {
          Instant now = clock.instant();
          selfExclusionRepository.save(
              new SelfExclusion(
                  UUID.randomUUID(),
                  playerB.getId(),
                  "midlogin-b@example.com",
                  "id-hash-b",
                  "SIX_MONTHS",
                  now.minusSeconds(5),
                  now.plusSeconds(86_400),
                  true,
                  now));
        });
  }

  @Test
  @DisplayName(
      "Lock ordering: concurrent refresh rotations and self-exclusion never deadlock and leave zero"
          + " active sessions")
  void concurrentRefreshAndSelfExclusionSerializeWithoutDeadlock() throws Exception {
    for (int round = 0; round < 5; round++) {
      String suffix = String.valueOf(round);
      Player player =
          savePlayer(
              "dl-" + suffix + "@example.com",
              "dl_player_" + suffix,
              "StrongPass123!",
              PlayerStatus.ACTIVE);

      List<String> refreshTokens = new ArrayList<>(4);
      for (int i = 0; i < 4; i++) {
        refreshTokens.add(
            authService
                .login(new LoginRequest("dl_player_" + suffix, "StrongPass123!"))
                .refreshToken());
      }

      int workers = refreshTokens.size() + 1;
      CountDownLatch ready = new CountDownLatch(workers);
      CountDownLatch start = new CountDownLatch(1);
      ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

      try (ExecutorService pool = Executors.newFixedThreadPool(workers)) {
        List<Future<?>> futures = new ArrayList<>(workers);
        for (String token : refreshTokens) {
          futures.add(
              pool.submit(() -> {
                ready.countDown();
                try {
                  assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                  authService.refresh(token);
                } catch (CasinoException ex) {
                  if (ex.getStatus() != HttpStatus.UNAUTHORIZED
                      && ex.getStatus() != HttpStatus.FORBIDDEN) {
                    unexpected.add(ex);
                  }
                } catch (Throwable t) {
                  unexpected.add(t);
                }
              }));
        }
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                txService.transitionToSelfExcludedAndRevokeTokens(
                    player.getId(),
                    "corr-dl-" + suffix,
                    ComplianceCheckType.INTERNAL_SELF_EXCLUSION,
                    ComplianceOutcome.EXCLUDED);
              } catch (Throwable t) {
                unexpected.add(t);
              }
            }));

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        for (Future<?> f : futures) {
          f.get(30, TimeUnit.SECONDS);
        }
      }

      assertThat(unexpected).isEmpty();
      Player updated = playerRepository.findById(player.getId()).orElseThrow();
      assertThat(updated.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);
      assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
          .isNotEmpty()
          .allMatch(RefreshToken::isRevoked);
    }
  }

  @Test
  @DisplayName(
      "PD-6: Concurrent refresh(R1) and logout(R1) serialize cleanly on the player row without"
          + " deadlock")
  void concurrentRefreshAndLogoutSerializeWithoutDeadlock() throws Exception {
    for (int round = 0; round < 5; round++) {
      String suffix = String.valueOf(round);
      Player player =
          savePlayer(
              "reflog-" + suffix + "@example.com",
              "reflog_player_" + suffix,
              "StrongPass123!",
              PlayerStatus.ACTIVE);
      String r1 =
          authService
              .login(new LoginRequest("reflog_player_" + suffix, "StrongPass123!"))
              .refreshToken();

      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      AtomicInteger refreshSucceeded = new AtomicInteger();
      AtomicInteger refreshRejected = new AtomicInteger();
      ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

      try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
        Future<?> refreshFuture =
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                authService.refresh(r1);
                refreshSucceeded.incrementAndGet();
              } catch (CasinoException ex) {
                if (ex.getStatus() == HttpStatus.UNAUTHORIZED
                    && "INVALID_REFRESH_TOKEN".equals(ex.getErrorCode())) {
                  refreshRejected.incrementAndGet();
                } else {
                  unexpected.add(ex);
                }
              } catch (Throwable t) {
                unexpected.add(t);
              }
            });
        Future<?> logoutFuture =
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                authService.logout(r1);
              } catch (Throwable t) {
                unexpected.add(t);
              }
            });

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        refreshFuture.get(30, TimeUnit.SECONDS);
        logoutFuture.get(30, TimeUnit.SECONDS);
      }

      assertThat(unexpected).isEmpty();
      assertThat(refreshSucceeded.get() + refreshRejected.get()).isEqualTo(1);
      List<RefreshToken> tokens = refreshTokenRepository.findAllByPlayerId(player.getId());
      if (refreshSucceeded.get() == 1) {
        // Refresh won: R1 revoked, R2 active; subsequent logout(R1) was a no-op.
        assertThat(tokens).hasSize(2);
        assertThat(tokens.stream().filter(RefreshToken::isRevoked).count()).isEqualTo(1);
      } else {
        // Logout won: R1 revoked before refresh; refresh detected reuse and left zero active
        // tokens.
        assertThat(tokens).hasSize(1).allMatch(RefreshToken::isRevoked);
      }
    }
  }

  private void assertConcurrentExclusionAbortsLogin(
      Player player, String username, Runnable concurrentExclusionAction) throws Exception {
    CountDownLatch enteredGamstop = new CountDownLatch(1);
    CountDownLatch releaseGamstop = new CountDownLatch(1);

    gamstopGate.arm(req -> {
      if (player.getEmail().equalsIgnoreCase(req.email())) {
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

    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<Throwable> loginOutcome =
          pool.submit(() -> {
            try {
              authService.login(new LoginRequest(username, "StrongPass123!"));
              return new AssertionError("Expected 403 SELF_EXCLUDED, but login succeeded");
            } catch (Throwable t) {
              return t;
            }
          });

      assertThat(enteredGamstop.await(10, TimeUnit.SECONDS)).isTrue();
      // Player has already passed password check and initial status pre-check; exclude now.
      concurrentExclusionAction.run();
      releaseGamstop.countDown();

      Throwable thrown = loginOutcome.get(15, TimeUnit.SECONDS);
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

    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  private Player savePlayer(
      String email, String username, String rawPassword, PlayerStatus status) {
    return playerRepository.save(
        new Player(
            UUID.randomUUID(),
            "Jane",
            "Doe",
            LocalDate.of(1992, 5, 14),
            "10 Downing Street",
            "London",
            "SW1A 2AA",
            "GB",
            email,
            username,
            Objects.requireNonNull(passwordEncoder.encode(rawPassword)),
            status,
            clock.instant()));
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

  @TestConfiguration
  static class GamstopGateTestConfig {

    @Bean
    GamstopGate gamstopGate() {
      return new GamstopGate();
    }

    @Bean
    static BeanPostProcessor gamstopPortGateWrapper(GamstopGate gate) {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName)
            throws BeansException {
          if (bean instanceof GamstopPort delegate && !(bean instanceof GatedGamstopPort)) {
            return new GatedGamstopPort(delegate, gate);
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
  }
}
