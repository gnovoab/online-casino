package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.domain.SelfExclusionRequest;
import com.gnovoab.casino.player.domain.SelfExclusionResponse;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.player.service.SelfExclusionService;
import com.gnovoab.casino.shared.error.CasinoException;
import java.time.Clock;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Self-Exclusion Concurrency Integration Tests (Single-Winner & Lock Ordering)")
class SelfExclusionConcurrencyIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private SelfExclusionService selfExclusionService;
  @Autowired private AuthService authService;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "Concurrent self-exclusion requests for the same player allow exactly 1 winner and reject"
          + " duplicates with 403 SELF_EXCLUDED")
  void concurrentSelfExclusionAllowsSingleWinner() throws Exception {
    Player player = saveActivePlayer("se-race@example.com", "se_race_player", "StrongPass123!");
    authService.login(new LoginRequest("se_race_player", "StrongPass123!"));

    int threads = 5;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    ConcurrentLinkedQueue<SelfExclusionResponse> winners = new ConcurrentLinkedQueue<>();
    AtomicInteger alreadyExcludedCount = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                winners.add(
                    selfExclusionService.selfExclude(
                        player.getId(),
                        new SelfExclusionRequest(
                            SelfExclusionDuration.SIX_MONTHS, "StrongPass123!")));
              } catch (CasinoException ex) {
                if (ex.getStatus() == HttpStatus.FORBIDDEN
                    && "SELF_EXCLUDED".equals(ex.getErrorCode())) {
                  alreadyExcludedCount.incrementAndGet();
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
    assertThat(alreadyExcludedCount.get()).isEqualTo(threads - 1);
    assertThat(selfExclusionRepository.count()).isEqualTo(1);
    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
        .hasSize(1)
        .allMatch(RefreshToken::isRevoked);
  }

  @Test
  @DisplayName(
      "Lock ordering: concurrent SelfExclusionService.selfExclude and refresh rotations never"
          + " deadlock and leave zero active sessions")
  void concurrentSelfExcludeAndRefreshNeverDeadlock() throws Exception {
    for (int round = 0; round < 3; round++) {
      String suffix = String.valueOf(round);
      Player player =
          saveActivePlayer(
              "Jane" + suffix,
              "se-dl-" + suffix + "@example.com",
              "se_dl_" + suffix,
              "StrongPass123!");
      List<String> refreshTokens = new ArrayList<>(3);
      for (int i = 0; i < 3; i++) {
        refreshTokens.add(
            authService
                .login(new LoginRequest("se_dl_" + suffix, "StrongPass123!"))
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
                selfExclusionService.selfExclude(
                    player.getId(),
                    new SelfExclusionRequest(SelfExclusionDuration.ONE_YEAR, "StrongPass123!"));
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
      assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
          .isEqualTo(PlayerStatus.SELF_EXCLUDED);
      assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
          .isNotEmpty()
          .allMatch(RefreshToken::isRevoked);
    }
  }

  private Player saveActivePlayer(String email, String username, String rawPassword) {
    return saveActivePlayer("Jane", email, username, rawPassword);
  }

  private Player saveActivePlayer(
      String firstName, String email, String username, String rawPassword) {
    return playerRepository.save(
        new Player(
            UUID.randomUUID(),
            firstName,
            "Doe",
            LocalDate.of(1992, 5, 14),
            "10 Downing Street",
            "London",
            "SW1A 2AA",
            "GB",
            email,
            username,
            Objects.requireNonNull(passwordEncoder.encode(rawPassword)),
            PlayerStatus.ACTIVE,
            clock.instant()));
  }
}
