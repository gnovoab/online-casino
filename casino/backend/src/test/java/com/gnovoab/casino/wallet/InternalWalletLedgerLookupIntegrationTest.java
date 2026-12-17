package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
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
@DisplayName(
    "Internal Read-Only Ledger Lookup Integration Tests (AC-WG-17..20, TM-H2, TM-H5, TM-M1)")
class InternalWalletLedgerLookupIntegrationTest {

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
  @Autowired private JwtService jwtService;
  @Autowired private Clock clock;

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
      "AC-WG-17: lookup returns settled WAGER/PAYOUT for ACTIVE and SELF_EXCLUDED without mutation")
  void lookupReturnsSettledEntriesReadOnly() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String wagerTx = wager(player.getId(), "round-009", "wager:round-009", "2.50");
    MvcResult wagerLookup =
        mockMvc
            .perform(lookup(player.getId(), "round-009", "WAGER", "classic-3reel"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().exists("RateLimit-Limit"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.transactionId").value(wagerTx))
            .andExpect(jsonPath("$.type").value("WAGER"))
            .andExpect(jsonPath("$.amount").value(2.50))
            .andExpect(jsonPath("$.balanceAfter").value(97.50))
            .andExpect(jsonPath("$.gameId").value("classic-3reel"))
            .andExpect(jsonPath("$.externalReferenceId").value("round-009"))
            .andReturn();
    String payoutTx = payout(player.getId(), "round-009", "payout:round-009", "12.50");
    mockMvc
        .perform(lookup(player.getId(), "round-009", "PAYOUT", "classic-3reel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(payoutTx))
        .andExpect(jsonPath("$.type").value("PAYOUT"))
        .andExpect(jsonPath("$.balanceAfter").value(110.00));

    // Repeat lookup returns identical receipt; zero mutation.
    MvcResult repeat =
        mockMvc
            .perform(lookup(player.getId(), "round-009", "WAGER", "classic-3reel"))
            .andExpect(status().isOk())
            .andReturn();
    assertThat(repeat.getResponse().getContentAsString())
        .isEqualTo(wagerLookup.getResponse().getContentAsString());

    long ledgerCount = ledgerEntryRepository.count();
    long idempotencyCount = idempotencyRecordRepository.count();
    BigDecimal balance = walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance();

    // SELF_EXCLUDED remains queryable.
    Player excluded = playerRepository.findById(player.getId()).orElseThrow();
    excluded.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(excluded);
    mockMvc
        .perform(lookup(player.getId(), "round-009", "WAGER", "classic-3reel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(wagerTx));
    mockMvc
        .perform(lookup(player.getId(), "round-009", "PAYOUT", "classic-3reel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(payoutTx));

    // Permanent read after >24h idempotency purge.
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(25)));
    idempotencyRecordRepository.deleteAll();
    mockMvc
        .perform(lookup(player.getId(), "round-009", "WAGER", "classic-3reel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(wagerTx));

    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCount);
    assertThat(idempotencyRecordRepository.count()).isZero();
    assertThat(idempotencyCount).isEqualTo(2);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(balance);
  }

  @Test
  @DisplayName(
      "AC-WG-17: lookup does not block on held players/wallets or ledger row FOR UPDATE locks")
  void lookupIsLockFree() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String txId = wager(player.getId(), "round-lock", "wager:round-lock", "2.50");
    UUID ledgerId = UUID.fromString(txId);

    try (LockHolder holder =
        holdLocks(
            new String[] {
              "SELECT id FROM players WHERE id = ? FOR UPDATE",
              "SELECT id FROM wallets WHERE player_id = ? FOR UPDATE"
            },
            player.getId())) {
      mockMvc
          .perform(lookup(player.getId(), "round-lock", "WAGER", "classic-3reel"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.transactionId").value(txId));
    }

    try (LockHolder holder =
        holdLocks(
            new String[] {"SELECT id FROM ledger_entries WHERE id = ? FOR UPDATE"}, ledgerId)) {
      mockMvc
          .perform(lookup(player.getId(), "round-lock", "WAGER", "classic-3reel"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.transactionId").value(txId));
    }
  }

  @Test
  @DisplayName(
      "AC-WG-18: absent/cross-game/cross-type 404s have identical full ProblemDetail bodies")
  void lookupLeakFreeNotFoundBodies() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String wagerTx = wager(player.getId(), "round-010", "wager:round-010", "2.50");
    UUID payoutOnlyId = UUID.randomUUID();
    LedgerEntry payoutOnly =
        new LedgerEntry(
            payoutOnlyId,
            walletRepository.findByPlayerId(player.getId()).orElseThrow().getId(),
            TransactionType.PAYOUT,
            new BigDecimal("5.00"),
            new BigDecimal("102.50"),
            "payout-only-key",
            "round-payout-only",
            "classic-3reel",
            InternalWalletTestSupport.BASE.plusSeconds(5));
    ledgerEntryRepository.saveAndFlush(payoutOnly);

    long ledgerCount = ledgerEntryRepository.count();
    long idempotencyCount = idempotencyRecordRepository.count();
    BigDecimal balance = walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance();

    MvcResult absent =
        mockMvc
            .perform(lookup(player.getId(), "round-missing", "WAGER", "classic-3reel"))
            .andExpect(status().isNotFound())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andReturn();
    MvcResult wrongGame =
        mockMvc
            .perform(lookup(player.getId(), "round-010", "WAGER", "fruit-5reel"))
            .andExpect(status().isNotFound())
            .andReturn();
    MvcResult crossType =
        mockMvc
            .perform(lookup(player.getId(), "round-010", "PAYOUT", "classic-3reel"))
            .andExpect(status().isNotFound())
            .andReturn();
    MvcResult symmetric =
        mockMvc
            .perform(lookup(player.getId(), "round-payout-only", "WAGER", "classic-3reel"))
            .andExpect(status().isNotFound())
            .andReturn();

    JsonNode absentBody = objectMapper.readTree(absent.getResponse().getContentAsString());
    for (MvcResult result : new MvcResult[] {wrongGame, crossType, symmetric}) {
      JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
      assertThat(body).isEqualTo(absentBody);
      assertThat(body.has("fieldErrors")).isFalse();
      assertThat(body.get("errorCode").asText()).isEqualTo("LEDGER_ENTRY_NOT_FOUND");
      assertThat(body.get("status").asInt()).isEqualTo(404);
      assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }

    // Follow-up: absent still absent; existing entries still retrievable with correct key.
    mockMvc
        .perform(lookup(player.getId(), "round-missing", "WAGER", "classic-3reel"))
        .andExpect(status().isNotFound())
        .andExpect(content().json(absent.getResponse().getContentAsString()));
    mockMvc
        .perform(lookup(player.getId(), "round-010", "WAGER", "classic-3reel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(wagerTx));
    mockMvc
        .perform(lookup(player.getId(), "round-payout-only", "PAYOUT", "classic-3reel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(payoutOnlyId.toString()));

    // Non-existent player returns 404 PLAYER_NOT_FOUND and creates no rows.
    UUID missingPlayer = UUID.randomUUID();
    mockMvc
        .perform(lookup(missingPlayer, "round-010", "WAGER", "classic-3reel"))
        .andExpect(status().isNotFound())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));

    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCount);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(idempotencyCount);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(balance);
  }

  @Test
  @DisplayName("AC-WG-19: pre-DB forbidden gameId 403 and player-JWT/unauthenticated 401")
  void lookupAuthorizationFailures() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-010", "wager:round-010", "2.50");
    long ledgerCount = ledgerEntryRepository.count();
    long idempotencyCount = idempotencyRecordRepository.count();
    BigDecimal balance = walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance();

    MvcResult existing =
        mockMvc
            .perform(lookup(player.getId(), "round-010", "WAGER", "blackjack"))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"))
            .andReturn();
    MvcResult missing =
        mockMvc
            .perform(lookup(UUID.randomUUID(), "round-010", "WAGER", "blackjack"))
            .andExpect(status().isForbidden())
            .andReturn();
    assertThat(objectMapper.readTree(missing.getResponse().getContentAsString()))
        .isEqualTo(objectMapper.readTree(existing.getResponse().getContentAsString()));

    String playerToken = jwtService.issueAccessToken(player.getId(), "lookup_user");
    for (MockHttpServletRequestBuilder request :
        new MockHttpServletRequestBuilder[] {
          get("/v1/internal/wallets/" + player.getId() + "/ledger-entries")
              .queryParam("externalReferenceId", "round-010")
              .queryParam("type", "WAGER")
              .queryParam("gameId", "classic-3reel")
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + playerToken)
              .header(HttpHeaders.ORIGIN, "http://localhost:5173"),
          get("/v1/internal/wallets/" + player.getId() + "/ledger-entries")
              .queryParam("externalReferenceId", "round-010")
              .queryParam("type", "WAGER")
              .queryParam("gameId", "classic-3reel")
              .header(HttpHeaders.ORIGIN, "http://localhost:5173")
        }) {
      mockMvc
          .perform(request)
          .andExpect(status().isUnauthorized())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
          .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCount);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(idempotencyCount);
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo(balance);
  }

  @Test
  @DisplayName(
      "AC-WG-20: malformed/missing/unsupported lookup inputs return leak-free 400 VALIDATION_ERROR")
  void lookupValidationFailures() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "round-010", "wager:round-010", "2.50");
    long ledgerCount = ledgerEntryRepository.count();
    long idempotencyCount = idempotencyRecordRepository.count();

    String token =
        InternalSecurityTestTokens.validServiceToken(InternalWalletTestSupport.CLOCK.instant());
    String base = "/v1/internal/wallets/" + player.getId() + "/ledger-entries";

    // Unsupported type values + missing params + malformed regex + malformed UUID.
    String[] queryCases = {
      "?externalReferenceId=round-010&type=DEPOSIT&gameId=classic-3reel",
      "?externalReferenceId=round-010&type=WITHDRAWAL&gameId=classic-3reel",
      "?externalReferenceId=round-010&type=BOGUS&gameId=classic-3reel",
      "?externalReferenceId=round-010&type=WAGER",
      "?type=WAGER&gameId=classic-3reel",
      "?externalReferenceId=round-010&gameId=classic-3reel",
      "?externalReferenceId=round%2010&type=WAGER&gameId=classic-3reel",
      "?externalReferenceId=round-010&type=WAGER&gameId=Classic-3Reel"
    };
    for (String query : queryCases) {
      mockMvc
          .perform(
              get(base + query)
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header(HttpHeaders.ORIGIN, "http://localhost:5173"))
          .andExpect(status().isBadRequest())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
          .andExpect(
              content()
                  .string(
                      org.hamcrest.Matchers.allOf(
                          org.hamcrest.Matchers.not(
                              org.hamcrest.Matchers.containsString("Classic-3Reel")),
                          org.hamcrest.Matchers.not(
                              org.hamcrest.Matchers.containsString("IllegalArgumentException")),
                          org.hamcrest.Matchers.not(
                              org.hamcrest.Matchers.containsString("UUID")))));
    }

    mockMvc
        .perform(
            get("/v1/internal/wallets/not-a-uuid/ledger-entries")
                .queryParam("externalReferenceId", "round-010")
                .queryParam("type", "WAGER")
                .queryParam("gameId", "classic-3reel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("not-a-uuid"))));

    long overlongRef = 129;
    String longRef = "a".repeat((int) overlongRef);
    mockMvc
        .perform(lookup(player.getId(), longRef, "WAGER", "classic-3reel"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCount);
    assertThat(idempotencyRecordRepository.count()).isEqualTo(idempotencyCount);
  }

  private MockHttpServletRequestBuilder lookup(
      UUID playerId, String externalRef, String type, String gameId) {
    return get("/v1/internal/wallets/" + playerId + "/ledger-entries")
        .queryParam("externalReferenceId", externalRef)
        .queryParam("type", type)
        .queryParam("gameId", gameId)
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer "
                + InternalSecurityTestTokens.validServiceToken(
                    InternalWalletTestSupport.CLOCK.instant()));
  }

  private String wager(UUID playerId, String externalRef, String key, String amount)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/v1/internal/wallets/" + playerId + "/wagers")
                    .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer "
                            + InternalSecurityTestTokens.validServiceToken(
                                InternalWalletTestSupport.CLOCK.instant()))
                    .header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"amount\":"
                            + amount
                            + ",\"gameId\":\"classic-3reel\",\"externalReferenceId\":\""
                            + externalRef
                            + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
    return objectMapper
        .readTree(result.getResponse().getContentAsString())
        .get("transactionId")
        .asText();
  }

  private String payout(UUID playerId, String externalRef, String key, String amount)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/v1/internal/wallets/" + playerId + "/payouts")
                    .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer "
                            + InternalSecurityTestTokens.validServiceToken(
                                InternalWalletTestSupport.CLOCK.instant()))
                    .header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"amount\":"
                            + amount
                            + ",\"gameId\":\"classic-3reel\",\"externalReferenceId\":\""
                            + externalRef
                            + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
    return objectMapper
        .readTree(result.getResponse().getContentAsString())
        .get("transactionId")
        .asText();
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
                "lookup-" + id + "@example.com",
                "lookup_" + id.toString().substring(0, 8),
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

  private LockHolder holdLocks(String[] sqlStatements, Object... args) throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CountDownLatch acquired = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
    Future<?> future =
        executor.submit(() ->
            txTemplate.executeWithoutResult(status -> {
              for (String sql : sqlStatements) {
                jdbcTemplate.queryForList(sql, args);
              }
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
