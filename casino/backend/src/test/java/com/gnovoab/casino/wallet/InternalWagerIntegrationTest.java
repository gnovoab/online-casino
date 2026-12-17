package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.InternalSecurityTestTokens;
import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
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
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"CASINO_LOCK_TIMEOUT_MS=500", "casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(InternalWalletTestSupport.ClockConfig.class)
@DisplayName("Internal WAGER Integration Tests (AC-WG-1/2/4/5/6/11/12/14, TM-H4/M1/M3)")
class InternalWagerIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalWalletTestSupport.registerServiceProperties(registry);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private Clock clock;
  @Autowired private MeterRegistry meterRegistry;

  private final ObjectMapper objectMapper = new ObjectMapper();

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
      "AC-WG-1: WAGER debits 2.50, persists ledger + marker, emits no-store/no-CORS headers")
  void wagerHappyPath() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");

    MvcResult result =
        mockMvc
            .perform(
                wagerRequest(
                        player.getId(),
                        "wager:round-001",
                        "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}")
                    .header(HttpHeaders.ORIGIN, "http://localhost:5173"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().exists("RateLimit-Limit"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.type").value("WAGER"))
            .andExpect(jsonPath("$.amount").value(2.50))
            .andExpect(jsonPath("$.balanceAfter").value(97.50))
            .andExpect(jsonPath("$.gameId").value("classic-3reel"))
            .andExpect(jsonPath("$.externalReferenceId").value("round-001"))
            .andReturn();

    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(body.get("transactionId").asText()).isNotBlank();
    assertThat(ledgerEntryRepository.findAll())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.getType()).isEqualTo(TransactionType.WAGER);
          assertThat(entry.getAmount()).isEqualByComparingTo("2.50");
          assertThat(entry.getBalanceAfter()).isEqualByComparingTo("97.50");
          assertThat(entry.getGameId()).isEqualTo("classic-3reel");
          assertThat(entry.getExternalReferenceId()).isEqualTo("round-001");
          assertThat(entry.getCreatedAt()).isEqualTo(InternalWalletTestSupport.BASE);
        });
    IdempotencyRecord marker =
        idempotencyRecordRepository
            .findById(
                new IdempotencyRecord.Id(
                    walletRepository.findByPlayerId(player.getId()).orElseThrow().getId(),
                    "wager:round-001"))
            .orElseThrow();
    assertThat(marker.getExpiresAt())
        .isEqualTo(InternalWalletTestSupport.BASE.plus(Duration.ofHours(24)));
    assertThat(meterRegistry.find("casino.wallet.game_transactions.total").counters())
        .allSatisfy(counter -> {
          assertThat(counter.getId().getTag("operation")).isNotNull();
          assertThat(counter.getId().getTag("outcome")).isNotNull();
          assertThat(counter.getId().getTag("game_id")).isNotNull();
          assertThat(counter.getId().getTag("caller_service")).isNotNull();
          assertThat(counter.getId().getTags())
              .extracting(io.micrometer.core.instrument.Tag::getKey)
              .containsExactlyInAnyOrder("operation", "outcome", "game_id", "caller_service");
          assertThat(counter.getId().getTags().toString())
              .doesNotContain(player.getId().toString())
              .doesNotContain("round-001");
        });
  }

  @Test
  @DisplayName("AC-WG-2: insufficient funds returns 422 and persists nothing")
  void wagerInsufficientFunds() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "1.00");

    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:round-002",
                "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-002\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_FUNDS"));

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("1.00");
    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(idempotencyRecordRepository.count()).isZero();
  }

  @Test
  @DisplayName("AC-WG-4: WAGER Tier 1 then Tier 2 permanent replay after 24h purge, zero writes")
  void wagerTwoTierReplay() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String body =
        "{\"amount\":5.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-003\"}";
    MvcResult first =
        mockMvc
            .perform(wagerRequest(player.getId(), "wager:round-003", body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.balanceAfter").value(95.00))
            .andReturn();
    String txId =
        objectMapper
            .readTree(first.getResponse().getContentAsString())
            .get("transactionId")
            .asText();

    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(23)));
    mockMvc
        .perform(wagerRequest(player.getId(), "wager:round-003", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(95.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(1);

    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(24)).plusSeconds(1));
    idempotencyRecordRepository.deleteAll();
    long ledgerCountBefore = ledgerEntryRepository.count();
    mockMvc
        .perform(wagerRequest(player.getId(), "wager:round-003-retry", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(95.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCountBefore);
    assertThat(idempotencyRecordRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  @Test
  @DisplayName("Expired-but-not-purged Idempotency-Key reused for a new round renews in place")
  void expiredMarkerRenewedForNewWager() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:shared-01",
                "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-old\"}"))
        .andExpect(status().isOk());

    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(24)).plusSeconds(1));
    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:shared-01",
                "{\"amount\":3.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-new\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.externalReferenceId").value("round-new"));

    Wallet wallet = walletRepository.findByPlayerId(player.getId()).orElseThrow();
    IdempotencyRecord renewed =
        idempotencyRecordRepository
            .findById(new IdempotencyRecord.Id(wallet.getId(), "wager:shared-01"))
            .orElseThrow();
    assertThat(renewed.getExpiresAt())
        .isEqualTo(InternalWalletTestSupport.CLOCK.instant().plus(Duration.ofHours(24)));
    assertThat(ledgerEntryRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("AC-WG-5: Tier 1 and Tier 2 conflicts return 409 and leave balance unchanged")
  void wagerConflicts() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String body =
        "{\"amount\":5.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-004\"}";
    mockMvc
        .perform(wagerRequest(player.getId(), "wager:round-004", body))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:round-004",
                "{\"amount\":6.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-004\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:round-004-new-key",
                "{\"amount\":6.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-004\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));

    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:round-004-new-key",
                "{\"amount\":5.00,\"gameId\":\"fruit-5reel\",\"externalReferenceId\":\"round-004\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));

    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("AC-WG-6: new WAGER for SELF_EXCLUDED fails 403 without cookie; replay returns 200")
  void selfExcludedWagerAndReplay() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String body =
        "{\"amount\":5.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-006\"}";
    MvcResult original =
        mockMvc
            .perform(wagerRequest(player.getId(), "wager:round-006", body))
            .andExpect(status().isOk())
            .andReturn();
    String txId =
        objectMapper
            .readTree(original.getResponse().getContentAsString())
            .get("transactionId")
            .asText();

    Player excluded = playerRepository.findById(player.getId()).orElseThrow();
    excluded.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(excluded);

    mockMvc
        .perform(
            wagerRequest(
                player.getId(),
                "wager:round-new-006",
                "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-new-006\"}"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    mockMvc
        .perform(wagerRequest(player.getId(), "wager:round-006", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(95.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(1);
    assertThat(playerRepository.findById(player.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);
  }

  @Test
  @DisplayName("AC-WG-11: bounds, per-service cap, strict regexes, and unknown JSON rejected 400")
  void wagerValidationErrors() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");

    for (String body :
        new String[] {
          "{\"amount\":0.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\"}",
          "{\"amount\":-1.00,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\"}",
          "{\"amount\":1.999,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\"}",
          "{\"amount\":10000.01,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\"}",
          "{\"amount\":1000.01,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\"}",
          "{\"amount\":2.50,\"gameId\":\"Classic-3Reel\",\"externalReferenceId\":\"round-011\"}",
          "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"bad space\"}",
          "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\",\"extra\":true}"
        }) {
      mockMvc
          .perform(wagerRequest(player.getId(), "wager:round-011", body))
          .andExpect(status().isBadRequest())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
          .andExpect(content().string(org.hamcrest.Matchers.not(containsString("bad space"))));
    }

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + player.getId() + "/wagers")
                .header(
                    HttpHeaders.AUTHORIZATION,
                    "Bearer "
                        + InternalSecurityTestTokens.validServiceToken(
                            InternalWalletTestSupport.CLOCK.instant()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-011\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
  }

  @Test
  @DisplayName("AC-WG-12: lock timeout rolls back 503 with no tombstone; retry succeeds")
  void wagerLockTimeoutRollsBack() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String body =
        "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-012\"}";

    try (LockHolder holder =
        holdLock("SELECT id FROM players WHERE id = ? FOR UPDATE", player.getId())) {
      mockMvc
          .perform(wagerRequest(player.getId(), "wager:round-012", body))
          .andExpect(status().isServiceUnavailable())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
    }
    assertThat(ledgerEntryRepository.count()).isZero();
    assertThat(idempotencyRecordRepository.count()).isZero();

    mockMvc
        .perform(wagerRequest(player.getId(), "wager:round-012", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(97.50));
  }

  @Test
  @DisplayName(
      "AC-WG-14: unauthorized gameId returns 403 GAME_ACCESS_DENIED for existing and missing player")
  void unauthorizedGameIdRejected() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    for (UUID id : new UUID[] {player.getId(), UUID.randomUUID()}) {
      mockMvc
          .perform(
              wagerRequest(
                  id,
                  "wager:round-014",
                  "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-014\"}"))
          .andExpect(status().isForbidden())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
    }
    assertThat(ledgerEntryRepository.count()).isZero();
  }

  private MockHttpServletRequestBuilder wagerRequest(UUID playerId, String key, String body) {
    return post("/v1/internal/wallets/" + playerId + "/wagers")
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer "
                + InternalSecurityTestTokens.validServiceToken(
                    InternalWalletTestSupport.CLOCK.instant()))
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private Player savePlayer(PlayerStatus status, String balance) {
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
                "wager-" + id + "@example.com",
                "wager_" + id.toString().substring(0, 8),
                "$2a$10$hash",
                status,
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
}
