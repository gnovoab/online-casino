package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.CasinoApplication;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.web.RateLimitProperties;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = CasinoApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(PlayerRateLimitIntegrationTest.MutableClockTestConfig.class)
@DisplayName(
    "Player Rate Limit Integration Tests (AC-NFR-1, board #34): wallet mutations and"
        + " self-exclusion")
class PlayerRateLimitIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-12-11T12:00:00Z");
  private static final String PASSWORD = "StrongPass123!";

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
  @Autowired private JwtService jwtService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;
  @Autowired private RateLimitProperties rateLimitProperties;

  @BeforeEach
  void setUp() {
    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(BASE);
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
      "AC-NFR-1: deposits and withdrawals share 30 requests/min per player; 31st is 429 with"
          + " Retry-After and ProblemDetail; window boundary restores the same Idempotency-Key")
  void walletMutationsShare30PerMinuteBudgetAndPreserveIdempotency() throws Exception {
    Player player = savePlayer("walletrl@example.com", "wallet_rl", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"));
    String token = issueToken(player);

    for (int i = 0; i < 30; i++) {
      String key = String.format("rl-key-%03d", i + 1);
      MockHttpServletRequestBuilder request =
          i % 2 == 0 ? depositRequest(token, key, "1.00") : withdrawalRequest(token, key, "1.00");
      mockMvc
          .perform(request)
          .andExpect(status().isOk())
          .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "30"))
          .andExpect(
              header().string(PlayerRateLimitFilter.HEADER_REMAINING, String.valueOf(29 - i)))
          .andExpect(header().string(PlayerRateLimitFilter.HEADER_RESET, "60"));
    }

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
    assertThat(ledgerEntryRepository.count()).isEqualTo(30);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(30);

    mockMvc
        .perform(
            depositRequest(token, "rl-key-031", "1.00")
                .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN))
        .andExpect(status().isTooManyRequests())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "30"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_RESET, "60"))
        .andExpect(
            header()
                .string(
                    HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN))
        .andExpect(
            header()
                .string(
                    HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS,
                    org.hamcrest.Matchers.containsString("RateLimit-Limit")))
        .andExpect(header().stringValues(HttpHeaders.VARY, org.hamcrest.Matchers.hasItem("Origin")))
        .andExpect(jsonPath("$.status").value(429))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"))
        .andExpect(jsonPath("$.detail").value("Rate limit exceeded. Please retry later."));

    // 429 short-circuits before the controller/service: no ledger row or idempotency tombstone.
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
    assertThat(ledgerEntryRepository.count()).isEqualTo(30);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(30);

    // Exact window boundary: the same Idempotency-Key now applies once (no tombstone from 429).
    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(BASE.plusSeconds(60));
    mockMvc
        .perform(depositRequest(token, "rl-key-031", "1.00"))
        .andExpect(status().isOk())
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "30"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, "29"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_RESET, "60"))
        .andExpect(jsonPath("$.balanceAfter").value(101.00));

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("101.00");
    assertThat(ledgerEntryRepository.count()).isEqualTo(31);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(31);
  }

  @Test
  @DisplayName(
      "AC-NFR-1: self-exclusion is limited to 5 requests/min per player; 401 responses carry"
          + " RateLimit headers and the 6th request is 429 without creating an exclusion")
  void selfExclusionLimitedTo5PerMinutePerPlayer() throws Exception {
    Player player = savePlayer("exclrl@example.com", "excl_rl", PlayerStatus.ACTIVE);
    String token = issueToken(player);

    for (int i = 0; i < 5; i++) {
      mockMvc
          .perform(selfExclusionRequest(token, "WrongPass999!"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"))
          .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "5"))
          .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, String.valueOf(4 - i)))
          .andExpect(header().string(PlayerRateLimitFilter.HEADER_RESET, "60"));
    }

    mockMvc
        .perform(selfExclusionRequest(token, PASSWORD))
        .andExpect(status().isTooManyRequests())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, "0"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_RESET, "60"))
        .andExpect(jsonPath("$.status").value(429))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));

    assertThat(selfExclusionRepository.count()).isZero();
    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.ACTIVE);

    MutableClockTestConfig.MUTABLE_CLOCK.setInstant(BASE.plusSeconds(60));
    mockMvc
        .perform(selfExclusionRequest(token, PASSWORD))
        .andExpect(status().isCreated())
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, "4"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_RESET, "60"))
        .andExpect(
            header()
                .string(
                    HttpHeaders.SET_COOKIE,
                    org.hamcrest.Matchers.containsString("__Secure-casino_rt=")))
        .andExpect(jsonPath("$.duration").value("SIX_MONTHS"));

    assertThat(selfExclusionRepository.count()).isEqualTo(1);
    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);
  }

  @Test
  @DisplayName(
      "401/403 ordering: unauthenticated 401 and self-excluded 403 win over an exhausted rate"
          + " limit, and no ledger/idempotency writes occur")
  void unauthenticated401AndSelfExcluded403WinOverExhaustedLimit() throws Exception {
    Player active = savePlayer("order@example.com", "order_user", PlayerStatus.ACTIVE);
    saveWallet(active.getId(), new BigDecimal("100.00"));
    String activeToken = issueToken(active);
    for (int i = 0; i < 30; i++) {
      mockMvc
          .perform(depositRequest(activeToken, String.format("rl-ord-%03d", i + 1), "1.00"))
          .andExpect(status().isOk());
    }
    long ledgerBefore = ledgerEntryRepository.count();

    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header("Idempotency-Key", "rl-ord-unauth")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1.00}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    Player excluded = savePlayer("orderexcl@example.com", "order_excl", PlayerStatus.SELF_EXCLUDED);
    saveWallet(excluded.getId(), new BigDecimal("100.00"));
    mockMvc
        .perform(depositRequest(issueToken(excluded), "rl-ord-excl", "1.00"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerBefore);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(30);

    Player selfExclusionPlayer = savePlayer("orderrl@example.com", "order_rl", PlayerStatus.ACTIVE);
    String selfExclusionToken = issueToken(selfExclusionPlayer);
    for (int i = 0; i < 5; i++) {
      mockMvc
          .perform(selfExclusionRequest(selfExclusionToken, "WrongPass999!"))
          .andExpect(status().isUnauthorized());
    }

    mockMvc
        .perform(
            post("/v1/players/me/self-exclusions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

    selfExclusionPlayer.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(selfExclusionPlayer);
    mockMvc
        .perform(selfExclusionRequest(selfExclusionToken, PASSWORD))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
    assertThat(selfExclusionRepository.count()).isZero();
  }

  @Test
  @DisplayName("Different players and different route families keep independent budgets")
  void playersAndRouteFamiliesAreIndependent() throws Exception {
    Player first = savePlayer("firstrl@example.com", "first_rl", PlayerStatus.ACTIVE);
    saveWallet(first.getId(), new BigDecimal("100.00"));
    String firstToken = issueToken(first);
    for (int i = 0; i < 30; i++) {
      mockMvc
          .perform(depositRequest(firstToken, String.format("rl-fst-%03d", i + 1), "1.00"))
          .andExpect(status().isOk());
    }
    mockMvc
        .perform(depositRequest(firstToken, "rl-fst-blocked", "1.00"))
        .andExpect(status().isTooManyRequests());

    Player second = savePlayer("secondrl@example.com", "second_rl", PlayerStatus.ACTIVE);
    saveWallet(second.getId(), new BigDecimal("100.00"));
    mockMvc
        .perform(depositRequest(issueToken(second), "rl-snd-001", "1.00"))
        .andExpect(status().isOk())
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, "29"));

    // First player's exhausted wallet bucket does not consume their self-exclusion bucket.
    mockMvc
        .perform(selfExclusionRequest(firstToken, "WrongPass999!"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_LIMIT, "5"))
        .andExpect(header().string(PlayerRateLimitFilter.HEADER_REMAINING, "4"));
  }

  @Test
  @DisplayName(
      "Concurrent burst of 45 wallet mutation requests from one player allows exactly 30 and"
          + " rejects 15 with 429, creating no ledger/idempotency rows")
  void concurrentWalletMutationBurstAllowsExactLimit() throws Exception {
    Player player = savePlayer("concrl@example.com", "conc_rl", PlayerStatus.ACTIVE);
    saveWallet(player.getId(), new BigDecimal("100.00"));
    String token = issueToken(player);
    int threads = 45;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger allowed = new AtomicInteger();
    AtomicInteger rejected = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        int index = i;
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                // Missing amount triggers 400 after the filter; avoids wallet-row lock
                // contention while exercising the full security chain concurrently.
                MvcResult result =
                    mockMvc
                        .perform(
                            post("/v1/wallets/me/deposits")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .header("Idempotency-Key", String.format("rl-conc-%03d", index))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .andReturn();
                int status = result.getResponse().getStatus();
                if (status == 429) {
                  assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
                  assertThat(result.getResponse().getContentAsString())
                      .contains("RATE_LIMIT_EXCEEDED");
                  rejected.incrementAndGet();
                } else if (status == 400) {
                  assertThat(result.getResponse().getHeader(PlayerRateLimitFilter.HEADER_LIMIT))
                      .isEqualTo("30");
                  allowed.incrementAndGet();
                } else {
                  unexpected.add(new AssertionError("Unexpected status: " + status));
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
    assertThat(allowed.get()).isEqualTo(30);
    assertThat(rejected.get()).isEqualTo(15);
    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(idempotencyRecordRepository.count()).isZero();
  }

  @Test
  @DisplayName("Configured defaults match AC-NFR-1: wallet 30/min and self-exclusion 5/min")
  void configuredDefaultsMatchAcceptanceCriteria() {
    assertThat(rateLimitProperties.walletMutationPerPlayerPerMinute()).isEqualTo(30);
    assertThat(rateLimitProperties.selfExclusionPerPlayerPerMinute()).isEqualTo(5);
    assertThat(rateLimitProperties.windowSeconds()).isEqualTo(60);
  }

  private MockHttpServletRequestBuilder depositRequest(
      String token, String key, String amountJson) {
    return post("/v1/wallets/me/deposits")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"amount\":" + amountJson + "}");
  }

  private MockHttpServletRequestBuilder withdrawalRequest(
      String token, String key, String amountJson) {
    return post("/v1/wallets/me/withdrawals")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"amount\":" + amountJson + "}");
  }

  private MockHttpServletRequestBuilder selfExclusionRequest(String token, String password) {
    return post("/v1/players/me/self-exclusions")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"" + password + "\"}");
  }

  private String issueToken(Player player) {
    return jwtService.issueAccessToken(player.getId(), player.getUsername());
  }

  private Player savePlayer(String email, String username, PlayerStatus status) {
    Player player =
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
            Objects.requireNonNull(passwordEncoder.encode(PASSWORD)),
            status,
            clock.instant());
    return playerRepository.saveAndFlush(player);
  }

  private void saveWallet(UUID playerId, BigDecimal balance) {
    walletRepository.saveAndFlush(
        new Wallet(UUID.randomUUID(), playerId, balance, Wallet.CURRENCY_PLAY, Instant.EPOCH));
  }

  static final class MutableClock extends Clock {
    private final AtomicReference<Instant> instant;

    MutableClock(Instant initial) {
      this.instant = new AtomicReference<>(initial);
    }

    void setInstant(Instant newInstant) {
      instant.set(newInstant);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Objects.requireNonNull(instant.get());
    }
  }

  @TestConfiguration
  static class MutableClockTestConfig {
    static final MutableClock MUTABLE_CLOCK = new MutableClock(BASE);

    @Bean
    @Primary
    MutableClock mutableClock() {
      return MUTABLE_CLOCK;
    }
  }
}
