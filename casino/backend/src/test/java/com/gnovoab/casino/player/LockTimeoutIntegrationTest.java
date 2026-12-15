package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.IdentityHashAdvisoryLock;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Objects;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Test posture: CASINO_LOCK_TIMEOUT_MS=500 (production default 5000) so lock conflicts fail
// fast in milliseconds; elapsed assertions allow a generous grace below the 20s holder
// safety release, proving the wait is bounded without boundary-flaky timing.
@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=500", "casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("PostgreSQL Lock Timeout Integration Tests (board #41)")
class LockTimeoutIntegrationTest {

  private static final Duration FAIL_FAST_GRACE = Duration.ofSeconds(5);

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private JwtService jwtService;
  @Autowired private IdentityHashService identityHashService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    selfExclusionRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName("Pooled connections carry the configured session lock_timeout (500ms in tests)")
  void pooledSessionLockTimeoutIsApplied() {
    String setting =
        jdbcTemplate.queryForObject("SELECT current_setting('lock_timeout')", String.class);

    assertThat(setting).isEqualTo("500ms");
  }

  @Test
  @DisplayName(
      "Advisory lock held by another transaction: self-exclusion fails fast with mapped 503"
          + " SERVICE_UNAVAILABLE (PersistenceException/55P03 path)")
  void advisoryLockHeldFailsFastWith503() throws Exception {
    Player player = saveActivePlayer("adv@example.com", "adv_user");
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());
    String identityHash =
        identityHashService.computeHash(
            player.getFirstName(), player.getLastName(), LocalDate.of(1992, 5, 14), "SW1A 2AA");
    long lockKey = IdentityHashAdvisoryLock.deriveLockKey(identityHash);

    try (LockHolder holder = holdLock("SELECT pg_advisory_xact_lock(?)", lockKey)) {
      long startedNanos = System.nanoTime();
      mockMvc
          .perform(
              post("/v1/players/me/self-exclusions")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"StrongPass123!\"}"))
          .andExpect(status().isServiceUnavailable())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(
              jsonPath("$.type").value("https://casino.gnovoab.com/errors/service-unavailable"))
          .andExpect(jsonPath("$.title").value("Service Unavailable"))
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(
              jsonPath("$.detail")
                  .value("A concurrent operation is in progress. Please retry shortly."))
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
      assertThat(Duration.ofNanos(System.nanoTime() - startedNanos)).isLessThan(FAIL_FAST_GRACE);
    }

    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.ACTIVE);
    assertThat(selfExclusionRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "Player row locked by another transaction: self-exclusion fails fast with mapped 503"
          + " SERVICE_UNAVAILABLE (PessimisticLockingFailureException path)")
  void playerRowLockHeldFailsFastWith503() throws Exception {
    Player player = saveActivePlayer("row@example.com", "row_user");
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    try (LockHolder holder =
        holdLock("SELECT id FROM players WHERE id = ? FOR UPDATE", player.getId())) {
      long startedNanos = System.nanoTime();
      mockMvc
          .perform(
              post("/v1/players/me/self-exclusions")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"StrongPass123!\"}"))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
          .andExpect(jsonPath("$.status").value(503));
      assertThat(Duration.ofNanos(System.nanoTime() - startedNanos)).isLessThan(FAIL_FAST_GRACE);
    }

    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.ACTIVE);
    assertThat(selfExclusionRepository.count()).isZero();
  }

  @Test
  @DisplayName(
      "Non-locking wallet read is unaffected while another transaction holds the"
          + " player row lock")
  void nonLockingReadUnaffectedWhileRowLocked() throws Exception {
    Player player = saveActivePlayer("read@example.com", "read_user");
    walletRepository.saveAndFlush(
        new Wallet(
            UUID.randomUUID(),
            player.getId(),
            Wallet.ZERO_BALANCE,
            Wallet.CURRENCY_PLAY,
            clock.instant()));
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    try (LockHolder holder =
        holdLock("SELECT id FROM players WHERE id = ? FOR UPDATE", player.getId())) {
      mockMvc
          .perform(get("/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.playerId").value(player.getId().toString()))
          .andExpect(jsonPath("$.currency").value("PLAY"));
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
                // Safety bound: even if the contender never times out, the holder releases.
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

  private Player saveActivePlayer(String email, String username) {
    return playerRepository.saveAndFlush(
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
            Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
            PlayerStatus.ACTIVE,
            clock.instant()));
  }
}
