package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetQueryService;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.BetPlacementService;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.PlacementTransactionService;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.PreCheckResult;
import com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation.WagerReconciliationSweeper;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedIngestionService;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedEventConsumer;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedGapCoordinator;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ReplayApplyResult;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.SequenceGapRecoveryWorker;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRow;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.dlq.DlqAlertRelay;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.replay.QuarantineReplayWorker;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.replay.ReplayClaimService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.ReadModelBootstrap;
import com.gnovoab.virtualsports.football.sportsbook.settlement.worker.SettlementDispatcher;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletGameIds;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    properties = {
      "spring.flyway.user=test",
      "spring.flyway.password=test",
      "football.workers.enabled=true",
      "football.workers.scheduling-enabled=false",
      "football.feed.consumer-auto-startup=false"
    })
@AutoConfigureMockMvc
@Testcontainers
@Import(Slice1FlowIntegrationTest.KafkaMockConfig.class)
@SuppressWarnings({"NullAway", "rawtypes", "unchecked"})
class Slice1FlowIntegrationTest {

  static final KafkaTemplate<Object, Object> KAFKA = org.mockito.Mockito.mock(KafkaTemplate.class);

  @TestConfiguration
  static class KafkaMockConfig {
    @Bean
    KafkaTemplate<Object, Object> kafkaTemplate() {
      return KAFKA;
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final KeyPair PLAYER_KEY = TestKeys.rsa();
  private static final String KID = "kid-1";
  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  private static HttpStubServer stubServer() {
    try {
      return new HttpStubServer();
    } catch (Exception ex) {
      throw new ExceptionInInitializerError(ex);
    }
  }

  static final HttpStubServer CASINO = stubServer();

  static {
    CASINO.respondAlways("/v1/matches/active", StubResponse.of(200, "{\"items\":[]}"));
  }

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("football.wallet.base-url", CASINO::baseUrl);
    registry.add("football.feed.snapshot-base-url", CASINO::baseUrl);
    registry.add("football.feed.snapshot-enabled", () -> "true");
    registry.add("football.auth.jwks-uri", () -> CASINO.baseUrl() + "/.well-known/jwks.json");
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FeedIngestionService feedIngestion;
  @Autowired private MatchReadModelService readModel;
  @Autowired private BetPlacementService placementService;
  @Autowired private BetQueryService betQueryService;
  @Autowired private PlacementTransactionService placementTransactionService;
  @Autowired private SettlementDispatcher settlementDispatcher;
  @Autowired private WagerReconciliationSweeper sweeper;
  @Autowired private QuarantineReplayWorker replayWorker;
  @Autowired private QuarantineBufferRepository quarantineBuffer;
  @Autowired private DlqAlertRelay dlqRelay;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private FeedEventConsumer feedEventConsumer;
  @Autowired private FeedGapCoordinator gapCoordinator;
  @Autowired private SequenceGapRecoveryWorker gapRecoveryWorker;
  @Autowired private ReadModelBootstrap readModelBootstrap;
  @Autowired private ReplayClaimService replayClaimService;

  @Autowired
  private com.gnovoab.virtualsports.football.sportsbook.quarantine.replay.ReplayRecoveryService
      replayRecoveryService;

  @Autowired
  private com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedApplyService
      feedApplyService;

  @Autowired private KafkaListenerEndpointRegistry listenerRegistry;

  private UUID playerId;
  private UUID otherPlayerId;
  private final Map<UUID, String> betStakes = new ConcurrentHashMap<>();
  private final AtomicInteger offsets = new AtomicInteger(1);

  @BeforeEach
  void setUp() throws Exception {
    jdbc.update("DELETE FROM settlement_outbox");
    jdbc.update("DELETE FROM bets");
    jdbc.update("DELETE FROM selection_results");
    jdbc.update("DELETE FROM market_selections");
    jdbc.update("DELETE FROM quarantine_buffer");
    jdbc.update("DELETE FROM processed_feed_messages");
    jdbc.update("DELETE FROM matches");
    CASINO.clear();
    offstesReset();
    betStakes.clear();
    CASINO.respondAlways(
        "/.well-known/jwks.json",
        new StubResponse(
            200,
            Map.of("ETag", "\"kid-1\"", "Cache-Control", "public, max-age=300"),
            TestKeys.jwksJson(TestKeys.jwk(PLAYER_KEY, KID))));
    playerId = UUID.randomUUID();
    otherPlayerId = UUID.randomUUID();
    installWalletResponders(fileName -> null);
    org.mockito.Mockito.reset(KAFKA);
    when(KAFKA.send(any(ProducerRecord.class)))
        .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
  }

  private void offstesReset() {
    offsets.set(1);
  }

  private interface Override {
    StubResponse respond(String path);
  }

  private void installWalletResponders(Override override) {
    String base = "/v1/internal/wallets/" + playerId;
    CASINO.respondWith(
        base + "/wagers",
        request -> {
          JsonNode body = JSON.readTree(request.body());
          UUID betId = UUID.fromString(body.get("externalReferenceId").asString());
          String amount = body.get("amount").decimalValue().toPlainString();
          betStakes.put(betId, amount);
          return StubResponse.of(
              200, receipt("WAGER", amount, betId.toString(), WalletGameIds.GAME_ID));
        });
    CASINO.respondWith(
        base + "/payouts",
        request -> {
          JsonNode body = JSON.readTree(request.body());
          return StubResponse.of(
              200,
              receipt(
                  "PAYOUT",
                  body.get("amount").decimalValue().toPlainString(),
                  body.get("externalReferenceId").asString(),
                  WalletGameIds.GAME_ID));
        });
    CASINO.respondWith(
        base + "/refunds",
        request -> {
          JsonNode body = JSON.readTree(request.body());
          return StubResponse.of(
              200,
              receipt(
                  "REFUND",
                  body.get("amount").decimalValue().toPlainString(),
                  body.get("externalReferenceId").asString(),
                  WalletGameIds.GAME_ID));
        });
    CASINO.respondWith(
        base + "/ledger-entries",
        request -> {
          String query = request.query();
          String ref = query.replaceAll(".*externalReferenceId=([^&]+).*", "$1");
          UUID betId = UUID.fromString(ref);
          String amount = betStakes.getOrDefault(betId, "0.00");
          return StubResponse.of(
              200, receipt("WAGER", amount, betId.toString(), WalletGameIds.GAME_ID));
        });
  }

  private String receipt(String type, String amount, String ref, String gameId) {
    return "{\"transactionId\":\""
        + UUID.randomUUID()
        + "\",\"walletId\":\""
        + playerId
        + "\",\"type\":\""
        + type
        + "\",\"amount\":"
        + amount
        + ",\"balanceAfter\":100.00,\"gameId\":\""
        + gameId
        + "\",\"externalReferenceId\":\""
        + ref
        + "\",\"createdAt\":\"2026-12-17T12:00:00Z\"}";
  }

  private String playerJwt(UUID subject) {
    return TestKeys.sign(
        PLAYER_KEY,
        KID,
        null,
        TestKeys.playerClaims(subject.toString(), Instant.now().getEpochSecond() + 300));
  }

  private Map<String, Object> commonEvent(String eventType, String seriesId, long seq) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("schemaVersion", 1);
    map.put("messageId", UUID.randomUUID().toString());
    map.put("seriesId", seriesId);
    map.put("sequenceNumber", seq);
    map.put("eventType", eventType);
    map.put("occurredAt", Instant.now().toString());
    return map;
  }

  private void ingest(
      String key, Map<String, Object> payload, String traceParent, String correlation) {
    byte[] bytes = JSON.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
    String headers =
        "{\"traceparent\":\""
            + (traceParent == null ? TRACEPARENT : traceParent)
            + "\",\"x-correlation-id\":\""
            + (correlation == null ? "corr-feed" : correlation)
            + "\"}";
    feedIngestion.ingest(
        new FeedRecordContext(
            "vs.soccer.match-events.v1",
            0,
            offsets.getAndIncrement(),
            key,
            bytes,
            headers,
            traceParent == null ? TRACEPARENT : traceParent,
            null,
            correlation == null ? "corr-feed" : correlation));
  }

  private void seedMatch(String seriesId, String oddsStatus, Instant validUntil) {
    Map<String, Object> fixture = commonEvent("FIXTURE", seriesId, 1);
    fixture.put("competitionId", "virtual-league-s1");
    fixture.put("competitionName", "Virtual Soccer League");
    fixture.put("homeTeam", "Northbridge FC");
    fixture.put("awayTeam", "Riverside Athletic");
    fixture.put("kickoffAt", Instant.now().plusSeconds(3600).toString());
    ingest(seriesId, fixture, null, null);
    Map<String, Object> odds = commonEvent("ODDS", seriesId, 2);
    odds.put("snapshotType", "PRE_MATCH");
    odds.put("validUntil", validUntil.toString());
    odds.put("oddsVersion", 1);
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("sc", "pre-match");
    info.put("co", "virtual-league-s1");
    info.put("pl", "round-1");
    info.put("plsc", "seed-smoke");
    odds.put("info", info);
    Map<String, Object> selection = new LinkedHashMap<>();
    selection.put("selectionCode", "HOME");
    selection.put("status", "OPEN");
    selection.put("odds", "2.10");
    Map<String, Object> market = new LinkedHashMap<>();
    market.put("marketId", "1X2");
    market.put("name", "Match Result (1X2)");
    market.put("status", oddsStatus);
    market.put("selections", List.of(selection));
    odds.put("markets", List.of(market));
    ingest(seriesId, odds, null, null);
  }

  private void resultEvent(String seriesId, long seq, String code, String result) {
    Map<String, Object> event = commonEvent("RESULT", seriesId, seq);
    Map<String, Object> outcome = new LinkedHashMap<>();
    outcome.put("marketId", "1X2");
    outcome.put("selectionCode", code);
    outcome.put("result", result);
    outcome.put("partial", false);
    event.put("results", List.of(outcome));
    ingest(seriesId, event, TRACEPARENT, "corr-result");
  }

  private String betBody(String seriesId, String stake) {
    return "{\"seriesId\":\""
        + seriesId
        + "\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":"
        + stake
        + ",\"expectedOdds\":\"2.10\",\"oddsVersion\":1}";
  }

  private MvcResult place(String jwt, String key, String body) throws Exception {
    return mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", key)
                .header("X-Correlation-Id", "corr-1")
                .header("traceparent", TRACEPARENT)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn();
  }

  private long walletRequestCount() {
    return CASINO.requests().stream().filter(r -> r.path().contains("/wallets/")).count();
  }

  @Test
  void matchesReadRequiresPlayerJwtAndHonestAvailability() throws Exception {
    seedMatch("vf-1", "OPEN", Instant.now().plusSeconds(300));
    mockMvc
        .perform(get("/v1/matches"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(get("/v1/matches").header("Authorization", "Bearer invalid.token.value"))
        .andExpect(status().isUnauthorized());
    String jwt = playerJwt(playerId);
    mockMvc
        .perform(
            get("/v1/matches")
                .header("Authorization", "Bearer " + jwt)
                .header("X-Correlation-Id", "corr-valid")
                .param("page", "0")
                .param("pageSize", "20"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().string("X-Correlation-Id", "corr-valid"))
        .andExpect(header().exists("RateLimit-Limit"))
        .andExpect(header().exists("RateLimit-Remaining"))
        .andExpect(header().exists("RateLimit-Reset"))
        .andExpect(jsonPath("$.totalItems").value(1))
        .andExpect(jsonPath("$.totalPages").value(1))
        .andExpect(jsonPath("$.items[0].seriesId").value("vf-1"))
        .andExpect(jsonPath("$.items[0].competitionName").value("Virtual Soccer League"))
        .andExpect(jsonPath("$.items[0].markets[0].marketId").value("1X2"))
        .andExpect(jsonPath("$.items[0].markets[0].name").value("Match Result (1X2)"))
        .andExpect(jsonPath("$.items[0].markets[0].status").value("OPEN"))
        .andExpect(jsonPath("$.items[0].markets[0].selections[0].selectionCode").value("HOME"))
        .andExpect(jsonPath("$.items[0].markets[0].selections[0].odds").value("2.10"))
        .andExpect(jsonPath("$.items[0].markets[0].selections[0].oddsVersion").value(1));
    mockMvc
        .perform(
            get("/v1/matches")
                .header("Authorization", "Bearer " + jwt)
                .header("X-Correlation-Id", "bad correlation id!"))
        .andExpect(status().isOk())
        .andExpect(header().exists("X-Correlation-Id"));
    mockMvc
        .perform(get("/v1/matches").header("Authorization", "Bearer " + jwt).param("page", "-1"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
  }

  @Test
  void placementHappyPathReplayConflictValidationAndPreCheckRejections() throws Exception {
    seedMatch("vf-1", "OPEN", Instant.now().plusSeconds(300));
    String jwt = playerJwt(playerId);
    String key = "idem-key-0001";
    MvcResult created = place(jwt, key, betBody("vf-1", "2.50"));
    assertThat(created.getResponse().getStatus()).isEqualTo(201);
    assertThat(created.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(created.getResponse().getHeader("X-Correlation-Id")).isEqualTo("corr-1");
    JsonNode body = JSON.readTree(created.getResponse().getContentAsString());
    UUID betId = UUID.fromString(body.get("betId").asString());
    assertThat(body.get("status").asString()).isEqualTo("OPEN");
    assertThat(body.get("currency").asString()).isEqualTo("PLAY");
    assertThat(body.get("stake").decimalValue()).isEqualByComparingTo("2.50");
    assertThat(body.get("acceptedOdds").asString()).isEqualTo("2.10");
    assertThat(body.has("payoutAmount")).isFalse();
    assertThat(body.has("failureCode")).isFalse();
    assertThat(walletRequestCount()).isEqualTo(1);
    HttpStubServer.RecordedRequest wagerRequest =
        CASINO.requests().stream()
            .filter(r -> r.path().endsWith("/wagers"))
            .findFirst()
            .orElseThrow();
    assertThat(wagerRequest.header("Idempotency-Key")).isEqualTo("wager:" + betId);
    assertThat(wagerRequest.header("authorization")).startsWith("Bearer ");
    assertThat(wagerRequest.header("X-Correlation-Id")).isEqualTo("corr-1");
    assertThat(wagerRequest.header("traceparent")).isEqualTo(TRACEPARENT);

    MvcResult replay = place(jwt, key, betBody("vf-1", "2.5"));
    assertThat(replay.getResponse().getStatus()).isEqualTo(200);
    assertThat(JSON.readTree(replay.getResponse().getContentAsString()).get("betId").asString())
        .isEqualTo(betId.toString());
    assertThat(walletRequestCount()).isEqualTo(1);

    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(betBody("vf-1", "3.00")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "bad")
                .contentType(MediaType.APPLICATION_JSON)
                .content(betBody("vf-1", "2.50")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0002")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.501,\"expectedOdds\":\"2.10\",\"oddsVersion\":1}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors[0].field").value("stake"));
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0003")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.50,\"expectedOdds\":\"2.20\",\"oddsVersion\":1}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("ODDS_MISMATCH"));
    long beforeRejects = walletRequestCount();

    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0004")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"seriesId\":\"vf-missing\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.50,\"expectedOdds\":\"2.10\",\"oddsVersion\":1}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("MATCH_NOT_FOUND"));
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0005")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"seriesId\":\"vf-1\",\"marketId\":\"NOPE\",\"selectionCode\":\"HOME\",\"stake\":2.50,\"expectedOdds\":\"2.10\",\"oddsVersion\":1}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("MARKET_NOT_FOUND"));
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0006")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"AWAY\",\"stake\":2.50,\"expectedOdds\":\"2.10\",\"oddsVersion\":1}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("SELECTION_NOT_FOUND"));
    assertThat(walletRequestCount()).isEqualTo(beforeRejects);

    jdbc.update("UPDATE market_selections SET valid_until = now() - interval '1 minute'");
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0007")
                .contentType(MediaType.APPLICATION_JSON)
                .content(betBody("vf-1", "2.50")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("ODDS_EXPIRED"));
    jdbc.update(
        "UPDATE market_selections SET valid_until = now() + interval '5 minutes', status = 'SUSPENDED'");
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0008")
                .contentType(MediaType.APPLICATION_JSON)
                .content(betBody("vf-1", "2.50")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("ODDS_SUSPENDED"));
    jdbc.update("UPDATE market_selections SET status = 'OPEN'");
    jdbc.update(
        "INSERT INTO selection_results (selection_id, result, partial, recorded_at, sequence_number, message_id)"
            + " SELECT id, 'WON', false, now(), 3, gen_random_uuid() FROM market_selections");
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0009")
                .contentType(MediaType.APPLICATION_JSON)
                .content(betBody("vf-1", "2.50")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("RESULT_CLOSED"));
    jdbc.update("DELETE FROM selection_results");
    jdbc.update(
        "UPDATE matches SET quarantined = true, quarantine_reason = 'TEST', quarantined_at = now()");
    mockMvc
        .perform(
            post("/v1/bets")
                .header("Authorization", "Bearer " + jwt)
                .header("Idempotency-Key", "idem-key-0010")
                .contentType(MediaType.APPLICATION_JSON)
                .content(betBody("vf-1", "2.50")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("MATCH_QUARANTINED"));
    assertThat(walletRequestCount()).isEqualTo(beforeRejects);

    mockMvc
        .perform(get("/v1/bets/" + betId).header("Authorization", "Bearer " + jwt))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("OPEN"));
    mockMvc
        .perform(
            get("/v1/bets/" + betId).header("Authorization", "Bearer " + playerJwt(otherPlayerId)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("BET_NOT_FOUND"));
    mockMvc
        .perform(get("/v1/bets").header("Authorization", "Bearer " + jwt))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalItems").value(1))
        .andExpect(jsonPath("$.items[0].betId").value(betId.toString()));
    mockMvc
        .perform(get("/v1/bets").header("Authorization", "Bearer " + jwt).param("status", "OPEN"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalItems").value(1))
        .andExpect(jsonPath("$.items[0].betId").value(betId.toString()));
    mockMvc
        .perform(get("/v1/bets").header("Authorization", "Bearer " + jwt).param("status", "BOGUS"))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(get("/v1/bets/not-a-uuid").header("Authorization", "Bearer " + jwt))
        .andExpect(status().isBadRequest());
  }

  @Test
  void walletTerminalRejectionsPersistFailedAndReplayWithoutSecondCall() throws Exception {
    seedMatch("vf-1", "OPEN", Instant.now().plusSeconds(300));
    String jwt = playerJwt(playerId);
    record Case(String code, int http, String body, int expectedStatus, String failureCode) {}
    List<Case> cases =
        List.of(
            new Case(
                "SELF_EXCLUDED", 403, "{\"errorCode\":\"SELF_EXCLUDED\"}", 403, "SELF_EXCLUDED"),
            new Case(
                "INSUFFICIENT_FUNDS",
                422,
                "{\"errorCode\":\"INSUFFICIENT_FUNDS\"}",
                422,
                "INSUFFICIENT_FUNDS"),
            new Case(
                "WAGER_REJECTED",
                422,
                "{\"errorCode\":\"GAME_ACCESS_DENIED\"}",
                422,
                "WAGER_REJECTED"),
            new Case(
                "SERVICE_UNAVAILABLE",
                503,
                "{\"errorCode\":\"SERVICE_UNAVAILABLE\"}",
                503,
                "SERVICE_UNAVAILABLE"));
    int i = 0;
    for (Case c : cases) {
      i++;
      CASINO.enqueue(StubResponse.of(c.http(), c.body()));
      String key = "terminal-key-" + i;
      MvcResult result = place(jwt, key, betBody("vf-1", "2.50"));
      assertThat(result.getResponse().getStatus()).isEqualTo(c.expectedStatus());
      assertThat(
              JSON.readTree(result.getResponse().getContentAsString()).get("errorCode").asString())
          .isEqualTo(c.failureCode());
      Map<String, Object> row =
          jdbc.queryForMap(
              "SELECT status, failure_code, failure_http_status FROM bets WHERE client_idempotency_key = ?",
              key);
      assertThat(row.get("status")).isEqualTo("FAILED");
      assertThat(row.get("failure_code")).isEqualTo(c.failureCode());
      assertThat(((Number) row.get("failure_http_status")).intValue()).isEqualTo(c.http());
      long callsBefore = walletRequestCount();
      MvcResult replay = place(jwt, key, betBody("vf-1", "2.50"));
      assertThat(replay.getResponse().getStatus()).isEqualTo(c.expectedStatus());
      assertThat(
              JSON.readTree(replay.getResponse().getContentAsString()).get("errorCode").asString())
          .isEqualTo(c.failureCode());
      assertThat(walletRequestCount()).isEqualTo(callsBefore);
    }
  }

  @Test
  void ambiguousWagerUnknownIsReconciledReadOnlyAcrossLookupOutcomes() throws Exception {
    seedMatch("vf-1", "OPEN", Instant.now().plusSeconds(300));
    String jwt = playerJwt(playerId);
    for (int i = 0; i < 4; i++) {
      CASINO.enqueue(StubResponse.of(429, ""));
    }
    MvcResult unknown = place(jwt, "unknown-key-1", betBody("vf-1", "2.50"));
    assertThat(unknown.getResponse().getStatus()).isEqualTo(202);
    JsonNode unknownBody = JSON.readTree(unknown.getResponse().getContentAsString());
    assertThat(unknownBody.get("status").asString()).isEqualTo("WAGER_UNKNOWN");
    UUID betId = UUID.fromString(unknownBody.get("betId").asString());
    betStakes.put(betId, "2.50");
    assertThat(
            CASINO.requests().stream()
                .filter(r -> r.path().endsWith("/wagers"))
                .map(r -> r.header("Idempotency-Key"))
                .distinct()
                .toList())
        .containsExactly("wager:" + betId);

    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?", betId);
    CASINO.enqueue(StubResponse.of(404, "{\"errorCode\":\"LEDGER_ENTRY_NOT_FOUND\"}"));
    sweeper.sweepOnce();
    Map<String, Object> failed =
        jdbc.queryForMap(
            "SELECT status, failure_code, failure_http_status FROM bets WHERE id = ?", betId);
    assertThat(failed.get("status")).isEqualTo("FAILED");
    assertThat(failed.get("failure_code")).isEqualTo("WAGER_NOT_COMMITTED");
    assertThat(failed.get("failure_http_status")).isNull();
    CASINO.clearRequests();
    MvcResult replayFailed = place(jwt, "unknown-key-1", betBody("vf-1", "2.50"));
    assertThat(replayFailed.getResponse().getStatus()).isEqualTo(200);
    assertThat(
            JSON.readTree(replayFailed.getResponse().getContentAsString()).get("status").asString())
        .isEqualTo("FAILED");
    assertThat(
            JSON.readTree(replayFailed.getResponse().getContentAsString())
                .get("failureCode")
                .asString())
        .isEqualTo("WAGER_NOT_COMMITTED");
    assertThat(walletRequestCount()).isZero();

    // confirmed debit, still open and fresh -> OPEN via barrier
    for (int i = 0; i < 4; i++) {
      CASINO.enqueue(StubResponse.of(429, ""));
    }
    MvcResult second = place(jwt, "unknown-key-2", betBody("vf-1", "1.00"));
    UUID secondId =
        UUID.fromString(
            JSON.readTree(second.getResponse().getContentAsString()).get("betId").asString());
    betStakes.put(secondId, "1.00");
    CASINO.clearRequests();
    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?", secondId);
    sweeper.sweepOnce();
    assertThat(jdbc.queryForObject("SELECT status FROM bets WHERE id = ?", String.class, secondId))
        .isEqualTo("OPEN");
    HttpStubServer.RecordedRequest lookupRequest =
        CASINO.requests().stream()
            .filter(r -> r.path().endsWith("/ledger-entries"))
            .findFirst()
            .orElseThrow();
    assertThat(lookupRequest.header("Idempotency-Key")).isNull();
    assertThat(lookupRequest.query()).contains("type=WAGER").contains("gameId=virtual-football");

    // confirmed late debit after finalize deadline -> REJECTED_REFUND_PENDING + one REFUND outbox
    for (int i = 0; i < 4; i++) {
      CASINO.enqueue(StubResponse.of(429, ""));
    }
    MvcResult third = place(jwt, "unknown-key-3", betBody("vf-1", "2.50"));
    UUID thirdId =
        UUID.fromString(
            JSON.readTree(third.getResponse().getContentAsString()).get("betId").asString());
    betStakes.put(thirdId, "2.50");
    jdbc.update(
        "UPDATE bets SET finalize_deadline = now() - interval '1 second' WHERE id = ?", thirdId);
    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?", thirdId);
    CASINO.clearRequests();
    sweeper.sweepOnce();
    assertThat(jdbc.queryForObject("SELECT status FROM bets WHERE id = ?", String.class, thirdId))
        .isEqualTo("REJECTED_REFUND_PENDING");
    Map<String, Object> outbox =
        jdbc.queryForMap(
            "SELECT operation, refund_reason, amount, idempotency_key, status FROM settlement_outbox WHERE bet_id = ?",
            thirdId);
    assertThat(outbox.get("operation")).isEqualTo("REFUND");
    assertThat(outbox.get("refund_reason")).isEqualTo("REJECTED_WAGER");
    assertThat(outbox.get("idempotency_key")).isEqualTo("refund:" + thirdId);
    assertThat(outbox.get("status")).isEqualTo("PENDING");
    sweeper.sweepOnce();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM settlement_outbox WHERE bet_id = ?", Integer.class, thirdId))
        .isEqualTo(1);
    assertThat(CASINO.requests().stream().noneMatch(r -> r.path().endsWith("/wagers"))).isTrue();

    // retryable lookup reschedules with exponential backoff
    for (int i = 0; i < 4; i++) {
      CASINO.enqueue(StubResponse.of(429, ""));
    }
    MvcResult fourth = place(jwt, "unknown-key-4", betBody("vf-1", "1.00"));
    UUID fourthId =
        UUID.fromString(
            JSON.readTree(fourth.getResponse().getContentAsString()).get("betId").asString());
    betStakes.put(fourthId, "1.00");
    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?", fourthId);
    for (int i = 0; i < 4; i++) {
      CASINO.enqueue(StubResponse.of(503, ""));
    }
    sweeper.sweepOnce();
    Map<String, Object> rescheduled =
        jdbc.queryForMap(
            "SELECT status, reconcile_attempts, reconcile_next_at, created_at FROM bets WHERE id = ?",
            fourthId);
    assertThat(rescheduled.get("status")).isEqualTo("WAGER_UNKNOWN");
    assertThat(((Number) rescheduled.get("reconcile_attempts")).intValue()).isEqualTo(1);
    assertThat(((java.sql.Timestamp) rescheduled.get("reconcile_next_at")).toInstant())
        .isAfter(((java.sql.Timestamp) rescheduled.get("created_at")).toInstant().plusSeconds(29));

    // 20h halt -> RECONCILIATION_REQUIRED without lookup
    jdbc.update("UPDATE bets SET created_at = now() - interval '21 hours' WHERE id = ?", fourthId);
    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?", fourthId);
    CASINO.clearRequests();
    sweeper.sweepOnce();
    assertThat(jdbc.queryForObject("SELECT status FROM bets WHERE id = ?", String.class, fourthId))
        .isEqualTo("RECONCILIATION_REQUIRED");
    assertThat(CASINO.requests()).isEmpty();
  }

  @Test
  void resultSettlesWonLostVoidAndDispatcherPaysLostZeroCalls() throws Exception {
    Instant validUntil = Instant.now().plusSeconds(300);
    seedMatch("vf-won", "OPEN", validUntil);
    seedMatch("vf-lost", "OPEN", validUntil);
    seedMatch("vf-void", "OPEN", validUntil);
    String jwt = playerJwt(playerId);
    place(jwt, "won-key-1", betBody("vf-won", "2.50"));
    place(jwt, "won-key-2", betBody("vf-won", "1.00"));
    place(jwt, "lost-key", betBody("vf-lost", "3.00"));
    place(jwt, "void-key", betBody("vf-void", "2.00"));
    CASINO.clearRequests();

    resultEvent("vf-won", 3, "HOME", "WON");
    resultEvent("vf-lost", 3, "HOME", "LOST");
    resultEvent("vf-void", 3, "HOME", "VOID");
    assertThat(walletRequestCount()).isZero();
    List<Map<String, Object>> wonBets =
        jdbc.queryForList(
            "SELECT stake, accepted_odds, status, payout_amount FROM bets WHERE series_id = 'vf-won' ORDER BY stake DESC");
    assertThat(wonBets).hasSize(2);
    assertThat(wonBets.get(0).get("status")).isEqualTo("SETTLED_WIN_PAYOUT_PENDING");
    assertThat((BigDecimal) wonBets.get(0).get("payout_amount")).isEqualByComparingTo("5.25");
    assertThat((BigDecimal) wonBets.get(1).get("payout_amount")).isEqualByComparingTo("2.10");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM bets WHERE series_id = 'vf-lost'", String.class))
        .isEqualTo("SETTLED_LOST");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM settlement_outbox o JOIN bets b ON b.id = o.bet_id WHERE b.series_id = 'vf-lost'",
                Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM bets WHERE series_id = 'vf-void'", String.class))
        .isEqualTo("SETTLED_VOID_REFUND_PENDING");
    List<Map<String, Object>> payouts =
        jdbc.queryForList(
            "SELECT o.operation, o.amount, o.idempotency_key, o.status, o.trace_parent, o.correlation_id FROM settlement_outbox o JOIN bets b ON b.id = o.bet_id WHERE b.series_id = 'vf-won' ORDER BY o.amount DESC");
    assertThat(payouts).hasSize(2);
    assertThat(payouts.get(0).get("operation")).isEqualTo("PAYOUT");
    assertThat(payouts.get(0).get("idempotency_key")).asString().startsWith("payout:");
    assertThat(payouts.get(0).get("trace_parent")).isEqualTo(TRACEPARENT);
    assertThat(payouts.get(0).get("correlation_id")).isEqualTo("corr-result");
    Map<String, Object> voidOutbox =
        jdbc.queryForMap(
            "SELECT o.operation, o.refund_reason, o.amount FROM settlement_outbox o JOIN bets b ON b.id = o.bet_id WHERE b.series_id = 'vf-void'");
    assertThat(voidOutbox.get("operation")).isEqualTo("REFUND");
    assertThat(voidOutbox.get("refund_reason")).isEqualTo("VOID");

    settlementDispatcher.dispatchOnce();
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM bets WHERE series_id = 'vf-lost'", String.class))
        .isEqualTo("SETTLED_LOST");
    assertThat(
            jdbc.queryForList("SELECT status FROM bets WHERE series_id = 'vf-won'", String.class))
        .containsOnly("SETTLED_WON");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM bets WHERE series_id = 'vf-void'", String.class))
        .isEqualTo("SETTLED_VOID");
    List<HttpStubServer.RecordedRequest> walletCalls =
        CASINO.requests().stream().filter(r -> r.path().contains("/wallets/")).toList();
    assertThat(walletCalls).hasSize(3);
    assertThat(walletCalls.stream().filter(r -> r.path().endsWith("/payouts")).count())
        .isEqualTo(2);
    assertThat(walletCalls.stream().filter(r -> r.path().endsWith("/refunds")).count())
        .isEqualTo(1);
    assertThat(
            walletCalls.stream()
                .allMatch(r ->
                    r.header("Idempotency-Key").startsWith("payout:")
                        || r.header("Idempotency-Key").startsWith("refund:")))
        .isTrue();
    assertThat(walletCalls.stream().anyMatch(r -> r.header("traceparent").equals(TRACEPARENT)))
        .isTrue();
    // no LOST wallet calls
    assertThat(walletCalls.stream().noneMatch(r -> r.path().contains("vf-lost"))).isTrue();
  }

  @Test
  void concurrentDispatcherReplicasClaimEachOutboxRowOnce() throws Exception {
    Instant validUntil = Instant.now().plusSeconds(300);
    seedMatch("vf-fan", "OPEN", validUntil);
    String jwt = playerJwt(playerId);
    for (int i = 0; i < 6; i++) {
      place(jwt, "fan-key-" + i, betBody("vf-fan", "1.00"));
    }
    CASINO.clearRequests();
    resultEvent("vf-fan", 3, "HOME", "WON");
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        futures.add(
            pool.submit(() -> {
              start.await();
              int total = 0;
              for (int round = 0; round < 5; round++) {
                total += settlementDispatcher.dispatchOnce();
              }
              return total;
            }));
      }
      start.countDown();
      for (Future<Integer> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(
            jdbc.queryForList("SELECT status FROM bets WHERE series_id = 'vf-fan'", String.class))
        .containsOnly("SETTLED_WON");
    List<String> keys =
        CASINO.requests().stream()
            .filter(r -> r.path().endsWith("/payouts"))
            .map(r -> r.header("Idempotency-Key"))
            .toList();
    assertThat(keys).hasSize(6);
    assertThat(keys.stream().distinct().count()).isEqualTo(6);
  }

  @Test
  void toctouFinalizeBarrierSerializesWithResultAndQuarantineAndDuplicateRaceIsSingle()
      throws Exception {
    seedMatch("vf-barrier", "OPEN", Instant.now().plusSeconds(300));
    PlaceBetRequest request =
        new PlaceBetRequest(
            "vf-barrier", "1X2", "HOME", new BigDecimal("2.50"), new BigDecimal("2.10"), 1);
    String hash = BetPlacementService.requestHash(request);
    PreCheckResult.Created created =
        (PreCheckResult.Created)
            placementTransactionService.preCheckAndInsert(playerId, "race-key", hash, request);
    UUID betId = created.bet().id();
    UUID token = created.placementToken();

    CountDownLatch resultLocked = new CountDownLatch(1);
    CountDownLatch releaseResult = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> resultTx =
          pool.submit(() -> {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.executeWithoutResult(status -> {
              jdbc.queryForObject(
                  "SELECT series_id FROM matches WHERE series_id = 'vf-barrier' FOR UPDATE",
                  String.class);
              Map<String, Object> selection =
                  jdbc.queryForMap(
                      "SELECT id FROM market_selections WHERE series_id = 'vf-barrier' FOR UPDATE");
              UUID selectionId = (UUID) selection.get("id");
              jdbc.update(
                  "INSERT INTO selection_results (selection_id, result, partial, recorded_at, sequence_number, message_id) VALUES (?, 'WON', false, now(), 3, gen_random_uuid())",
                  selectionId);
              resultLocked.countDown();
              try {
                releaseResult.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
              }
            });
          });
      resultLocked.await(10, TimeUnit.SECONDS);
      Future<com.gnovoab.virtualsports.football.sportsbook.bet.placement.FinalizeStatus>
          finalizeFuture =
              pool.submit(() ->
                  placementTransactionService.finalizeConfirmedWager(
                      betId,
                      token,
                      UUID.randomUUID(),
                      new BigDecimal("97.50"),
                      WalletCallContext.empty()));
      Thread.sleep(200);
      releaseResult.countDown();
      resultTx.get(10, TimeUnit.SECONDS);
      var finalizeStatus = finalizeFuture.get(10, TimeUnit.SECONDS);
      assertThat(finalizeStatus.status()).isEqualTo(BetStatus.REJECTED_REFUND_PENDING);
      assertThat(jdbc.queryForObject("SELECT status FROM bets WHERE id = ?", String.class, betId))
          .isEqualTo("REJECTED_REFUND_PENDING");
      assertThat(
              jdbc.queryForObject(
                  "SELECT count(*) FROM settlement_outbox WHERE bet_id = ?", Integer.class, betId))
          .isEqualTo(1);
      assertThat(
              jdbc.queryForObject(
                  "SELECT operation FROM settlement_outbox WHERE bet_id = ?", String.class, betId))
          .isEqualTo("REFUND");
    } finally {
      pool.shutdownNow();
    }

    // quarantine during finalize blocks OPEN
    seedMatch("vf-quar", "OPEN", Instant.now().plusSeconds(300));
    PlaceBetRequest qReq =
        new PlaceBetRequest(
            "vf-quar", "1X2", "HOME", new BigDecimal("1.00"), new BigDecimal("2.10"), 1);
    PreCheckResult.Created qCreated =
        (PreCheckResult.Created)
            placementTransactionService.preCheckAndInsert(
                playerId, "q-key", BetPlacementService.requestHash(qReq), qReq);
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    tx.executeWithoutResult(status ->
        jdbc.update(
            "UPDATE matches SET quarantined = true, quarantine_reason = 'TEST', quarantined_at = now() WHERE series_id = 'vf-quar'"));
    assertThat(
            placementTransactionService
                .finalizeConfirmedWager(
                    qCreated.bet().id(),
                    qCreated.placementToken(),
                    UUID.randomUUID(),
                    new BigDecimal("97.50"),
                    WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.REJECTED_REFUND_PENDING);

    // concurrent duplicate placement race creates one bet and one wallet call
    seedMatch("vf-race", "OPEN", Instant.now().plusSeconds(300));
    String jwt = playerJwt(playerId);
    CASINO.clearRequests();
    ExecutorService racePool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<MvcResult>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        futures.add(
            racePool.submit(() -> {
              start.await();
              return place(jwt, "dup-race-key", betBody("vf-race", "2.50"));
            }));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<MvcResult> future : futures) {
        statuses.add(future.get(30, TimeUnit.SECONDS).getResponse().getStatus());
      }
      assertThat(statuses).allMatch(status -> status == 200 || status == 201 || status == 202);
    } finally {
      racePool.shutdownNow();
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM bets WHERE player_id = ? AND client_idempotency_key = 'dup-race-key'",
                Integer.class,
                playerId))
        .isEqualTo(1);
    assertThat(CASINO.requests().stream().filter(r -> r.path().endsWith("/wagers")).count())
        .isEqualTo(1);
  }

  @Test
  void poisonSiblingIsolationBufferDlqReplayAndUnattributedKey() throws Exception {
    Instant validUntil = Instant.now().plusSeconds(300);
    seedMatch("vf-a", "OPEN", validUntil);
    seedMatch("vf-b", "OPEN", validUntil);

    Map<String, Object> poison = commonEvent("ODDS", "vf-a", 3);
    String poisonMessageId = (String) poison.get("messageId");
    poison.put("schemaVersion", 2);
    ingest("vf-a", poison, TRACEPARENT, "corr-poison");
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantined FROM matches WHERE series_id = 'vf-a'", Boolean.class))
        .isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantine_reason FROM matches WHERE series_id = 'vf-a'", String.class))
        .isEqualTo("UNSUPPORTED_SCHEMA_VERSION");
    Map<String, Object> trigger =
        jdbc.queryForMap(
            "SELECT is_quarantine_trigger, error_code, message_id FROM quarantine_buffer WHERE series_id = 'vf-a'");
    assertThat(trigger.get("is_quarantine_trigger")).isEqualTo(true);
    assertThat(trigger.get("error_code")).isEqualTo("UNSUPPORTED_SCHEMA_VERSION");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM processed_feed_messages WHERE message_id = ?::uuid",
                Integer.class,
                poisonMessageId))
        .isZero();

    // sibling match B continues applying events
    Map<String, Object> bOdds = commonEvent("ODDS", "vf-b", 3);
    bOdds.put("snapshotType", "PRE_MATCH");
    bOdds.put("validUntil", validUntil.toString());
    bOdds.put("oddsVersion", 2);
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("sc", "pre-match");
    info.put("co", "virtual-league-s1");
    info.put("pl", "round-1");
    info.put("plsc", "seed-smoke");
    bOdds.put("info", info);
    Map<String, Object> sel = new LinkedHashMap<>();
    sel.put("selectionCode", "HOME");
    sel.put("status", "OPEN");
    sel.put("odds", "2.20");
    Map<String, Object> market = new LinkedHashMap<>();
    market.put("marketId", "1X2");
    market.put("name", "Match Result (1X2)");
    market.put("status", "OPEN");
    market.put("selections", List.of(sel));
    bOdds.put("markets", List.of(market));
    ingest("vf-b", bOdds, null, null);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id = 'vf-b'", Long.class))
        .isEqualTo(3L);
    assertThat(
            jdbc.queryForObject(
                "SELECT odds_value FROM market_selections WHERE series_id = 'vf-b'",
                BigDecimal.class))
        .isEqualByComparingTo("2.20");

    // subsequent event for quarantined A is buffered (not applied, not processed)
    Map<String, Object> aNext = commonEvent("ODDS", "vf-a", 3);
    aNext.put("snapshotType", "PRE_MATCH");
    aNext.put("validUntil", validUntil.toString());
    aNext.put("oddsVersion", 2);
    aNext.put("info", info);
    aNext.put("markets", List.of(market));
    ingest("vf-a", aNext, null, null);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM quarantine_buffer WHERE series_id = 'vf-a'", Integer.class))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id = 'vf-a'", Long.class))
        .isEqualTo(2L);

    // DLQ relay publishes exact envelope for trigger rows only and marks published
    ArgumentCaptor<ProducerRecord> captor = ArgumentCaptor.forClass(ProducerRecord.class);
    assertThat(dlqRelay.relayOnce()).isEqualTo(1);
    org.mockito.Mockito.verify(KAFKA).send(captor.capture());
    ProducerRecord sent = captor.getValue();
    assertThat(sent.topic()).isEqualTo("vs.soccer.sportsbook.dlq.v1");
    assertThat(sent.key()).isEqualTo("vf-a");
    JsonNode dlq = JSON.readTree((String) sent.value());
    assertThat(dlq.get("alertSchemaVersion").asInt()).isEqualTo(1);
    assertThat(dlq.get("originalTopic").asString()).isEqualTo("vs.soccer.match-events.v1");
    assertThat(dlq.get("seriesId").asString()).isEqualTo("vf-a");
    assertThat(dlq.get("errorCode").asString()).isEqualTo("UNSUPPORTED_SCHEMA_VERSION");
    assertThat(dlq.get("traceId").asString()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(dlq.get("correlationId").asString()).isEqualTo("corr-poison");
    assertThat(dlq.get("originalPayload").asString()).contains("schemaVersion");
    assertThat(dlq.get("originalPayloadTruncated").asBoolean()).isFalse();
    assertThat(dlq.has("messageId")).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM quarantine_buffer WHERE series_id = 'vf-a' AND is_quarantine_trigger AND dlq_published_at IS NULL",
                Integer.class))
        .isZero();

    // deterministic replay failure stops, keeps quarantined, resets replay state and re-alerts
    jdbc.update(
        "UPDATE matches SET replay_state = 'REQUESTED', replay_requested_at = now() WHERE series_id = 'vf-a'");
    replayWorker.replayOnce();
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantined FROM matches WHERE series_id = 'vf-a'", Boolean.class))
        .isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT replay_state FROM matches WHERE series_id = 'vf-a'", String.class))
        .isEqualTo("NONE");
    assertThat(
            jdbc.queryForObject(
                "SELECT replay_outcome FROM quarantine_buffer WHERE series_id = 'vf-a' AND is_quarantine_trigger",
                String.class))
        .isEqualTo("FAILED");
    assertThat(
            jdbc.queryForObject(
                "SELECT applied_at FROM quarantine_buffer WHERE series_id = 'vf-a' AND is_quarantine_trigger",
                java.sql.Timestamp.class))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT dlq_published_at FROM quarantine_buffer WHERE series_id = 'vf-a' AND is_quarantine_trigger",
                java.sql.Timestamp.class))
        .isNull();

    // successful replay: poison trigger is fixed by adding the missing selection, buffered row
    // applies in order
    seedMatch("vf-c", "OPEN", validUntil);
    Map<String, Object> resultPoison = commonEvent("RESULT", "vf-c", 3);
    Map<String, Object> unknownOutcome = new LinkedHashMap<>();
    unknownOutcome.put("marketId", "1X2");
    unknownOutcome.put("selectionCode", "GHOST");
    unknownOutcome.put("result", "WON");
    unknownOutcome.put("partial", false);
    resultPoison.put("results", List.of(unknownOutcome));
    ingest("vf-c", resultPoison, null, null);
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantine_reason FROM matches WHERE series_id = 'vf-c'", String.class))
        .isEqualTo("UNKNOWN_SELECTION");
    Map<String, Object> cAfter = commonEvent("ODDS", "vf-c", 4);
    cAfter.put("snapshotType", "PRE_MATCH");
    cAfter.put("validUntil", validUntil.toString());
    cAfter.put("oddsVersion", 2);
    cAfter.put("info", info);
    Map<String, Object> cSel = new LinkedHashMap<>();
    cSel.put("selectionCode", "HOME");
    cSel.put("status", "OPEN");
    cSel.put("odds", "2.30");
    Map<String, Object> cMarket = new LinkedHashMap<>();
    cMarket.put("marketId", "1X2");
    cMarket.put("name", "Match Result (1X2)");
    cMarket.put("status", "OPEN");
    cMarket.put("selections", List.of(cSel));
    cAfter.put("markets", List.of(cMarket));
    ingest("vf-c", cAfter, null, null);
    jdbc.update(
        "INSERT INTO market_selections (id, series_id, market_id, market_name, selection_code, status, odds_value, odds_version, valid_until, last_feed_sequence, created_at, updated_at) VALUES (gen_random_uuid(), 'vf-c', '1X2', 'Match Result (1X2)', 'GHOST', 'OPEN', 2.0, 1, now() + interval '5 minutes', 2, now(), now())");
    jdbc.update(
        "UPDATE matches SET replay_state = 'REQUESTED', replay_requested_at = now() WHERE series_id = 'vf-c'");
    replayWorker.replayOnce();
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantined FROM matches WHERE series_id = 'vf-c'", Boolean.class))
        .isFalse();
    assertThat(
            jdbc.queryForObject(
                "SELECT replay_state FROM matches WHERE series_id = 'vf-c'", String.class))
        .isEqualTo("NONE");
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantine_reason FROM matches WHERE series_id = 'vf-c'", String.class))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM quarantine_buffer WHERE series_id = 'vf-c' AND applied_at IS NOT NULL AND replay_outcome = 'APPLIED'",
                Integer.class))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id = 'vf-c'", Long.class))
        .isEqualTo(4L);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM processed_feed_messages WHERE series_id = 'vf-c'",
                Integer.class))
        .isEqualTo(4);

    // malformed key quarantines as unattributed sentinel and publishes critical alert
    ingest(null, commonEvent("FIXTURE", "vf-x", 1), null, null);
    Map<String, Object> unattributed =
        jdbc.queryForMap(
            "SELECT series_id, error_code FROM quarantine_buffer WHERE series_id = '__UNATTRIBUTED__'");
    assertThat(unattributed.get("series_id")).isEqualTo("__UNATTRIBUTED__");
    assertThat(unattributed.get("error_code")).isEqualTo("UNATTRIBUTED_KEY");
  }

  @Test
  void dispatcherBoundsTerminalReconciliationAndRetryBackoff() throws Exception {
    Instant validUntil = Instant.now().plusSeconds(300);
    seedMatch("vf-halt", "OPEN", validUntil);
    seedMatch("vf-term", "OPEN", validUntil);
    seedMatch("vf-retry", "OPEN", validUntil);
    String jwt = playerJwt(playerId);
    place(jwt, "halt-key", betBody("vf-halt", "1.00"));
    place(jwt, "term-key", betBody("vf-term", "1.00"));
    place(jwt, "retry-key", betBody("vf-retry", "1.00"));
    resultEvent("vf-halt", 3, "HOME", "WON");
    resultEvent("vf-term", 3, "HOME", "WON");
    resultEvent("vf-retry", 3, "HOME", "WON");
    jdbc.update(
        "UPDATE settlement_outbox o SET created_at = now() - interval '21 hours' FROM bets b WHERE b.id = o.bet_id AND b.series_id = 'vf-halt'");
    jdbc.update(
        "UPDATE settlement_outbox o SET next_attempt_at = now() + interval '1 hour' FROM bets b WHERE b.id = o.bet_id AND b.series_id IN ('vf-term', 'vf-retry')");
    CASINO.clearRequests();
    settlementDispatcher.dispatchOnce();
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM bets WHERE series_id = 'vf-halt'", String.class))
        .isEqualTo("RECONCILIATION_REQUIRED");
    assertThat(CASINO.requests()).isEmpty();

    jdbc.update(
        "UPDATE settlement_outbox o SET next_attempt_at = now() - interval '1 second' FROM bets b WHERE b.id = o.bet_id AND b.series_id = 'vf-term'");
    CASINO.enqueue(StubResponse.of(409, "{\"errorCode\":\"SETTLEMENT_CONFLICT\"}"));
    settlementDispatcher.dispatchOnce();
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM bets WHERE series_id = 'vf-term'", String.class))
        .isEqualTo("RECONCILIATION_REQUIRED");
    assertThat(
            jdbc.queryForObject(
                "SELECT o.status FROM settlement_outbox o JOIN bets b ON b.id = o.bet_id WHERE b.series_id = 'vf-term'",
                String.class))
        .isEqualTo("RECONCILIATION_REQUIRED");

    jdbc.update(
        "UPDATE settlement_outbox o SET next_attempt_at = now() - interval '1 second' FROM bets b WHERE b.id = o.bet_id AND b.series_id = 'vf-retry'");
    for (int i = 0; i < 4; i++) {
      CASINO.enqueue(StubResponse.of(503, ""));
    }
    settlementDispatcher.dispatchOnce();
    Map<String, Object> retry =
        jdbc.queryForMap(
            "SELECT o.status, o.attempt_count, o.next_attempt_at, o.last_error_code, o.locked_until FROM settlement_outbox o JOIN bets b ON b.id = o.bet_id WHERE b.series_id = 'vf-retry'");
    assertThat(retry.get("status")).isEqualTo("PENDING");
    assertThat(((Number) retry.get("attempt_count")).intValue()).isEqualTo(1);
    assertThat(retry.get("last_error_code")).isEqualTo("WALLET_UNAVAILABLE");
    assertThat(retry.get("locked_until")).isNull();
    jdbc.update(
        "UPDATE settlement_outbox o SET next_attempt_at = now() - interval '1 second' FROM bets b WHERE b.id = o.bet_id AND b.series_id = 'vf-retry'");
    CASINO.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "7"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    settlementDispatcher.dispatchOnce();
    Map<String, Object> retry2 =
        jdbc.queryForMap(
            "SELECT o.attempt_count, o.next_attempt_at, o.last_error_code FROM settlement_outbox o JOIN bets b ON b.id = o.bet_id WHERE b.series_id = 'vf-retry'");
    assertThat(((Number) retry2.get("attempt_count")).intValue()).isEqualTo(2);
    assertThat(retry2.get("last_error_code")).isEqualTo("RATE_LIMIT_EXCEEDED");
    assertThat(((java.sql.Timestamp) retry2.get("next_attempt_at")).toInstant())
        .isAfter(Instant.now().plusSeconds(5));
  }

  private String snapshotJson(String seriesId, long lastSequence, boolean withResult) {
    String result = withResult ? ",\"result\":{\"result\":\"WON\",\"partial\":false}" : "";
    return "{\"seriesId\":\""
        + seriesId
        + "\",\"competitionId\":\"virtual-league-s1\",\"competitionName\":\"Virtual Soccer League\","
        + "\"homeTeam\":\"Northbridge FC\",\"awayTeam\":\"Riverside Athletic\","
        + "\"kickoffAt\":\""
        + Instant.now().plusSeconds(3600)
        + "\",\"lastSequenceNumber\":"
        + lastSequence
        + ",\"markets\":[{\"marketId\":\"1X2\",\"name\":\"Match Result (1X2)\","
        + "\"status\":\"OPEN\",\"selections\":[{\"selectionCode\":\"HOME\",\"status\":\"OPEN\","
        + "\"odds\":\"2.10\",\"oddsVersion\":1,\"validUntil\":\""
        + Instant.now().plusSeconds(300)
        + "\""
        + result
        + "}]}]}";
  }

  private ConsumerRecord<String, String> gapOddsRecord(
      String seriesId, long sequence, UUID messageId) {
    Map<String, Object> odds = commonEvent("ODDS", seriesId, sequence);
    odds.put("messageId", messageId.toString());
    odds.put("snapshotType", "PRE_MATCH");
    odds.put("validUntil", Instant.now().plusSeconds(300).toString());
    odds.put("oddsVersion", 2);
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("sc", "pre-match");
    info.put("co", "virtual-league-s1");
    info.put("pl", "round-1");
    info.put("plsc", "seed-smoke");
    odds.put("info", info);
    Map<String, Object> selection = new LinkedHashMap<>();
    selection.put("selectionCode", "HOME");
    selection.put("status", "OPEN");
    selection.put("odds", "2.20");
    Map<String, Object> market = new LinkedHashMap<>();
    market.put("marketId", "1X2");
    market.put("name", "Match Result (1X2)");
    market.put("status", "OPEN");
    market.put("selections", List.of(selection));
    odds.put("markets", List.of(market));
    RecordHeaders headers = new RecordHeaders();
    headers.add("traceparent", TRACEPARENT.getBytes(StandardCharsets.UTF_8));
    headers.add("x-correlation-id", "corr-gap".getBytes(StandardCharsets.UTF_8));
    return new ConsumerRecord<>(
        "vs.soccer.match-events.v1",
        0,
        offsets.getAndIncrement(),
        -1L,
        TimestampType.NO_TIMESTAMP_TYPE,
        -1,
        -1,
        seriesId,
        JSON.writeValueAsString(odds),
        headers,
        Optional.empty());
  }

  @Test
  void sequenceGapPausesPartitionRecoversViaSnapshotAndFencesWithoutOffsetSkip() throws Exception {
    seedMatch("vf-gap", "OPEN", Instant.now().plusSeconds(300));
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-gap'", Long.class))
        .isEqualTo(2L);
    String snapshot = snapshotJson("vf-gap", 4, false);
    CASINO.respondWith(
        "/v1/matches/vf-gap/snapshot",
        request -> StubResponse.of(200, "{\"snapshot\":" + snapshot + "}"));
    UUID messageId = UUID.randomUUID();
    ConsumerRecord<String, String> record = gapOddsRecord("vf-gap", 4, messageId);
    Acknowledgment ack = org.mockito.Mockito.mock(Acknowledgment.class);
    feedEventConsumer.onRecord(record, ack);
    org.mockito.Mockito.verify(ack, org.mockito.Mockito.never()).acknowledge();
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-gap'", Long.class))
        .isEqualTo(2L);
    assertThat(gapCoordinator.pendingCount()).isEqualTo(1);
    MessageListenerContainer container =
        listenerRegistry.getListenerContainer("football-feed-consumer");
    TopicPartition partition = new TopicPartition("vs.soccer.match-events.v1", 0);
    assertThat(container.isPartitionPauseRequested(partition)).isTrue();

    assertThat(gapRecoveryWorker.recoveryTick()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-gap'", Long.class))
        .isEqualTo(4L);
    assertThat(gapCoordinator.pendingCount()).isZero();
    assertThat(container.isPartitionPauseRequested(partition)).isFalse();

    Acknowledgment ackAfterRecovery = org.mockito.Mockito.mock(Acknowledgment.class);
    feedEventConsumer.onRecord(record, ackAfterRecovery);
    org.mockito.Mockito.verify(ackAfterRecovery).acknowledge();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM processed_feed_messages WHERE message_id = ?::uuid",
                Integer.class,
                messageId))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-gap'", Long.class))
        .isEqualTo(4L);
  }

  @Test
  void readModelBootstrapSeedsSnapshotMonotonically() {
    String snapshot = snapshotJson("vf-boot", 2, true);
    CASINO.respondWith(
        "/v1/matches/active", request -> StubResponse.of(200, "{\"items\":[" + snapshot + "]}"));
    assertThat(readModelBootstrap.bootstrapOnce()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-boot'", Long.class))
        .isEqualTo(2L);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM market_selections WHERE series_id='vf-boot' AND selection_code='HOME'",
                String.class))
        .isEqualTo("OPEN");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM selection_results r JOIN market_selections s ON s.id = r.selection_id WHERE s.series_id='vf-boot'",
                Integer.class))
        .isEqualTo(1);
    String stale = snapshotJson("vf-boot", 1, false);
    CASINO.respondWith(
        "/v1/matches/active", request -> StubResponse.of(200, "{\"items\":[" + stale + "]}"));
    assertThat(readModelBootstrap.bootstrapOnce()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-boot'", Long.class))
        .isEqualTo(2L);
  }

  @Test
  void expiredInProgressReplayLeaseIsReclaimedAndOldWorkerFenced() throws Exception {
    Instant now = Instant.now();
    UUID oldToken = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO matches (series_id, competition_id, competition_name, home_team, away_team, kickoff_at, last_applied_sequence, quarantined, quarantine_reason, quarantined_at, replay_state, replay_requested_at, replay_lease_owner, replay_lease_token, replay_lease_expires_at, created_at, updated_at) VALUES ('vf-replay','league','League','Home','Away', ?, 0, true, 'INVALID_JSON', ?, 'IN_PROGRESS', ?, 'crashed-worker', ?, ?, ?, ?)",
        Timestamp.from(now.plusSeconds(3600)),
        Timestamp.from(now.minusSeconds(7200)),
        Timestamp.from(now.minusSeconds(7200)),
        oldToken,
        Timestamp.from(now.minusSeconds(60)),
        Timestamp.from(now.minusSeconds(7200)),
        Timestamp.from(now.minusSeconds(7200)));
    String oddsPayload =
        "{\"schemaVersion\":1,\"messageId\":\""
            + UUID.randomUUID()
            + "\",\"seriesId\":\"vf-replay\",\"sequenceNumber\":1,\"eventType\":\"FIXTURE\","
            + "\"occurredAt\":\"2026-12-17T12:00:00Z\",\"competitionId\":\"league\","
            + "\"competitionName\":\"League\",\"homeTeam\":\"Home\",\"awayTeam\":\"Away\","
            + "\"kickoffAt\":\""
            + now.plusSeconds(3600)
            + "\"}";
    jdbc.update(
        "INSERT INTO quarantine_buffer (topic, partition, kafka_offset, series_id, message_id, sequence_number, schema_version, payload, headers, error_code, is_quarantine_trigger, received_at) VALUES ('vs.soccer.match-events.v1', 0, 77, 'vf-replay', ?, 1, 1, ?, '{}'::jsonb, 'INVALID_JSON', true, ?)",
        UUID.randomUUID(),
        oddsPayload.getBytes(StandardCharsets.UTF_8),
        Timestamp.from(now.minusSeconds(7200)));
    assertThat(
            jdbc.update(
                "UPDATE matches SET replay_state='REQUESTED' WHERE series_id='vf-replay' AND quarantined=true AND replay_state='NONE'"))
        .isZero();
    MatchRow claimed =
        replayClaimService.claim("new-worker").stream()
            .filter(match -> match.seriesId().equals("vf-replay"))
            .findFirst()
            .orElseThrow();
    assertThat(claimed.replayLeaseToken()).isNotEqualTo(oldToken);
    assertThat(claimed.replayState()).isEqualTo(ReplayState.IN_PROGRESS);
    QuarantineBufferRow buffered =
        quarantineBuffer.findByCoordinates("vs.soccer.match-events.v1", 0, 77L).orElseThrow();
    assertThat(feedApplyService.applyReplay(buffered, "vf-replay", oldToken))
        .isEqualTo(ReplayApplyResult.LEASE_LOST);
    jdbc.update(
        "UPDATE matches SET replay_lease_expires_at = now() - interval '1 minute' WHERE series_id='vf-replay'");
    assertThat(replayWorker.replayOnce()).isGreaterThanOrEqualTo(1);
    Map<String, Object> after =
        jdbc.queryForMap(
            "SELECT quarantined, replay_state, replay_lease_token FROM matches WHERE series_id='vf-replay'");
    assertThat(after.get("quarantined")).isEqualTo(false);
    assertThat(after.get("replay_state")).isEqualTo("NONE");
    assertThat(after.get("replay_lease_token")).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-replay'",
                Long.class))
        .isEqualTo(1L);
  }

  @Test
  void inProgressReplayWithNullLeaseExpiryIsReclaimedWithFreshTokenAndOldWorkerFenced()
      throws Exception {
    Instant now = Instant.now();
    jdbc.update(
        "INSERT INTO matches (series_id, competition_id, competition_name, home_team, away_team, kickoff_at, last_applied_sequence, quarantined, quarantine_reason, quarantined_at, replay_state, replay_requested_at, replay_lease_owner, replay_lease_token, replay_lease_expires_at, created_at, updated_at) VALUES ('vf-replay-null','league','League','Home','Away', ?, 0, true, 'INVALID_JSON', ?, 'IN_PROGRESS', ?, NULL, NULL, NULL, ?, ?)",
        Timestamp.from(now.plusSeconds(3600)),
        Timestamp.from(now.minusSeconds(7200)),
        Timestamp.from(now.minusSeconds(7200)),
        Timestamp.from(now.minusSeconds(7200)),
        Timestamp.from(now.minusSeconds(7200)));
    String fixturePayload =
        "{\"schemaVersion\":1,\"messageId\":\""
            + UUID.randomUUID()
            + "\",\"seriesId\":\"vf-replay-null\",\"sequenceNumber\":1,"
            + "\"eventType\":\"FIXTURE\",\"occurredAt\":\"2026-12-17T12:00:00Z\","
            + "\"competitionId\":\"league\",\"competitionName\":\"League\","
            + "\"homeTeam\":\"Home\",\"awayTeam\":\"Away\",\"kickoffAt\":\""
            + now.plusSeconds(3600)
            + "\"}";
    jdbc.update(
        "INSERT INTO quarantine_buffer (topic, partition, kafka_offset, series_id, message_id, sequence_number, schema_version, payload, headers, error_code, is_quarantine_trigger, received_at) VALUES ('vs.soccer.match-events.v1', 0, 78, 'vf-replay-null', ?, 1, 1, ?, '{}'::jsonb, 'INVALID_JSON', true, ?)",
        UUID.randomUUID(),
        fixturePayload.getBytes(StandardCharsets.UTF_8),
        Timestamp.from(now.minusSeconds(7200)));
    assertThat(
            jdbc.update(
                "UPDATE matches SET replay_state='REQUESTED' WHERE series_id='vf-replay-null' AND quarantined=true AND replay_state='NONE'"))
        .isZero();
    MatchRow claimed =
        replayClaimService.claim("new-worker-null").stream()
            .filter(match -> match.seriesId().equals("vf-replay-null"))
            .findFirst()
            .orElseThrow();
    assertThat(claimed.replayState()).isEqualTo(ReplayState.IN_PROGRESS);
    assertThat(claimed.replayLeaseToken()).isNotNull();
    assertThat(claimed.replayLeaseExpiresAt()).isNotNull();
    QuarantineBufferRow buffered =
        quarantineBuffer.findByCoordinates("vs.soccer.match-events.v1", 0, 78L).orElseThrow();
    assertThat(feedApplyService.applyReplay(buffered, "vf-replay-null", UUID.randomUUID()))
        .isEqualTo(ReplayApplyResult.LEASE_LOST);
    jdbc.update(
        "UPDATE matches SET replay_lease_expires_at = now() - interval '1 minute' WHERE series_id='vf-replay-null'");
    assertThat(replayWorker.replayOnce()).isGreaterThanOrEqualTo(1);
    Map<String, Object> after =
        jdbc.queryForMap(
            "SELECT quarantined, replay_state, replay_lease_owner, replay_lease_token, replay_lease_expires_at FROM matches WHERE series_id='vf-replay-null'");
    assertThat(after.get("quarantined")).isEqualTo(false);
    assertThat(after.get("replay_state")).isEqualTo("NONE");
    assertThat(after.get("replay_lease_owner")).isNull();
    assertThat(after.get("replay_lease_token")).isNull();
    assertThat(after.get("replay_lease_expires_at")).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT last_applied_sequence FROM matches WHERE series_id='vf-replay-null'",
                Long.class))
        .isEqualTo(1L);
  }

  @Test
  void replayFailureResetsOnlyFailingTriggerDlqMarkerNotHistoricalTriggers() {
    Instant now = Instant.now();
    UUID token = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO matches (series_id, competition_id, competition_name, home_team, away_team, kickoff_at, last_applied_sequence, quarantined, quarantine_reason, quarantined_at, replay_state, replay_requested_at, replay_lease_owner, replay_lease_token, replay_lease_expires_at, created_at, updated_at) VALUES ('vf-multi-trigger','league','League','Home','Away', ?, 0, true, 'INVALID_JSON', ?, 'IN_PROGRESS', ?, 'worker', ?, ?, ?, ?)",
        Timestamp.from(now.plusSeconds(3600)),
        Timestamp.from(now.minusSeconds(120)),
        Timestamp.from(now.minusSeconds(120)),
        token,
        Timestamp.from(now.plusSeconds(60)),
        Timestamp.from(now.minusSeconds(120)),
        Timestamp.from(now.minusSeconds(120)));
    for (int i = 0; i < 2; i++) {
      jdbc.update(
          "INSERT INTO quarantine_buffer (topic, partition, kafka_offset, series_id, message_id, sequence_number, schema_version, payload, headers, error_code, is_quarantine_trigger, dlq_published_at, received_at) VALUES ('vs.soccer.match-events.v1', 0, ?, 'vf-multi-trigger', ?, ?, 1, ?, '{}'::jsonb, 'INVALID_JSON', true, ?, ?)",
          90L + i,
          UUID.randomUUID(),
          i == 0 ? 1L : 2L,
          "not-json".getBytes(StandardCharsets.UTF_8),
          Timestamp.from(now.minusSeconds(60)),
          Timestamp.from(now.minusSeconds(120)));
    }
    Long firstId =
        jdbc.queryForObject(
            "SELECT id FROM quarantine_buffer WHERE series_id='vf-multi-trigger' AND kafka_offset=90",
            Long.class);
    Long secondId =
        jdbc.queryForObject(
            "SELECT id FROM quarantine_buffer WHERE series_id='vf-multi-trigger' AND kafka_offset=91",
            Long.class);
    assertThat(replayRecoveryService.markFailedAndReset(secondId, "vf-multi-trigger", token, now))
        .isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT dlq_published_at FROM quarantine_buffer WHERE id = ?",
                Timestamp.class,
                firstId))
        .isNotNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT dlq_published_at FROM quarantine_buffer WHERE id = ?",
                Timestamp.class,
                secondId))
        .isNull();
  }
}
