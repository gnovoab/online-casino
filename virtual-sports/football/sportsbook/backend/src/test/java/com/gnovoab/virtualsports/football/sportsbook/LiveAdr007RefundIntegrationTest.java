package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.BetPlacementService;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.FinalizeStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.PlacementTransactionService;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.PreCheckResult;
import com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation.WagerReconciliationSweeper;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedIngestionService;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.settlement.worker.SettlementDispatcher;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WagerOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCreditOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletGameIds;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletRefundPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletWagerPort;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in live cross-service verification of the refund-dependent Slice 1 paths (REQ-FB-019,
 * REQ-FB-020, VOID branch of REQ-FB-021, REQ-FB-022) against the real {@code casino} backend's
 * merged ADR-007 {@code POST /v1/internal/wallets/{playerId}/refunds} endpoint (PR #74).
 *
 * <p>Runs only through {@code ./gradlew :sportsbook:liveAdr007Test} (JUnit tag {@code live}); the
 * standard {@code test}/{@code check} task excludes it so football CI remains standalone. Requires
 * Docker and a built {@code casino/backend} bootJar (see README).
 */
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
@Tag("live")
@Import(LiveAdr007RefundIntegrationTest.KafkaMockConfig.class)
@SuppressWarnings({"NullAway", "rawtypes", "unchecked"})
@DisplayName("Live ADR-007 refund-dependent verification against merged casino /refunds (#129)")
class LiveAdr007RefundIntegrationTest {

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
  private static final String SERVICE_KID = "virtual-football-2026-01";
  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  private static volatile LiveCasino liveCasino;
  private static volatile HttpStubServer auxServer;

  private static synchronized LiveCasino casinoLive() {
    if (liveCasino == null) {
      liveCasino = LiveCasino.start();
    }
    return liveCasino;
  }

  private static synchronized HttpStubServer aux() {
    if (auxServer == null) {
      try {
        HttpStubServer server = new HttpStubServer();
        server.respondAlways(
            "/.well-known/jwks.json",
            new StubResponse(
                200,
                Map.of("ETag", "\"kid-1\"", "Cache-Control", "public, max-age=300"),
                TestKeys.jwksJson(TestKeys.jwk(PLAYER_KEY, KID))));
        server.respondAlways("/v1/matches/active", StubResponse.of(200, "{\"items\":[]}"));
        auxServer = server;
      } catch (IOException ex) {
        throw new ExceptionInInitializerError(ex);
      }
    }
    return auxServer;
  }

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    LiveCasino casino = casinoLive();
    HttpStubServer stub = aux();
    registry.add("football.wallet.base-url", () -> casino.baseUrl());
    registry.add("football.wallet.service-jwt.private-key", () -> casino.servicePrivateKeyBase64());
    registry.add("football.wallet.service-jwt.kid", () -> SERVICE_KID);
    registry.add("football.auth.jwks-uri", () -> stub.baseUrl() + "/.well-known/jwks.json");
    registry.add("football.feed.snapshot-base-url", stub::baseUrl);
    registry.add("football.feed.snapshot-enabled", () -> "true");
  }

  @AfterAll
  static void tearDownLiveDependencies() {
    synchronized (LiveAdr007RefundIntegrationTest.class) {
      if (liveCasino != null) {
        liveCasino.close();
        liveCasino = null;
      }
      if (auxServer != null) {
        auxServer.close();
        auxServer = null;
      }
    }
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FeedIngestionService feedIngestion;
  @Autowired private PlacementTransactionService placementTransactionService;
  @Autowired private SettlementDispatcher settlementDispatcher;
  @Autowired private WagerReconciliationSweeper sweeper;
  @Autowired private WalletWagerPort walletWagerPort;
  @Autowired private WalletRefundPort walletRefundPort;

  private UUID playerId;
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
    offsets.set(1);
    playerId = UUID.randomUUID();
    casinoLive().seedPlayer(playerId, new BigDecimal("100.00"));
    org.mockito.Mockito.reset(KAFKA);
    when(KAFKA.send(any(org.apache.kafka.clients.producer.ProducerRecord.class)))
        .thenReturn(CompletableFuture.completedFuture(null));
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
                .header("X-Correlation-Id", "corr-live")
                .header("traceparent", TRACEPARENT)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn();
  }

  private String betStatus(UUID betId) {
    return jdbc.queryForObject("SELECT status FROM bets WHERE id = ?", String.class, betId);
  }

  private Map<String, Object> outboxRow(UUID betId) {
    return jdbc.queryForMap(
        "SELECT operation, refund_reason, amount, idempotency_key, status, completed_at"
            + " FROM settlement_outbox WHERE bet_id = ?",
        betId);
  }

  private List<CasinoLedgerRow> ledger(UUID player) {
    return casinoLive().ledger(player);
  }

  private BigDecimal balance(UUID player) {
    return casinoLive().balance(player);
  }

  @Test
  @DisplayName(
      "REQ-FB-019: TOCTOU finalize barrier routes a confirmed debit to REFUND/REJECTED_WAGER on the live casino ledger")
  void toctouFinalizeBarrierRejectionRefundsLiveCasinoWager() {
    seedMatch("vf-live-toctou", "OPEN", Instant.now().plusSeconds(300));
    PlaceBetRequest request =
        new PlaceBetRequest(
            "vf-live-toctou", "1X2", "HOME", new BigDecimal("2.50"), new BigDecimal("2.10"), 1);
    PreCheckResult.Created created =
        (PreCheckResult.Created)
            placementTransactionService.preCheckAndInsert(
                playerId, "live-toctou-key", BetPlacementService.requestHash(request), request);
    UUID betId = created.bet().id();
    WalletCallContext context = new WalletCallContext("corr-live-toctou", TRACEPARENT, null);

    WagerOutcome wagerOutcome =
        walletWagerPort.wager(playerId, betId, new BigDecimal("2.50"), context);
    assertThat(wagerOutcome).isInstanceOf(WagerOutcome.Confirmed.class);
    WagerOutcome.Confirmed confirmed = (WagerOutcome.Confirmed) wagerOutcome;
    assertThat(confirmed.balanceAfter()).isEqualByComparingTo("97.50");
    assertThat(balance(playerId)).isEqualByComparingTo("97.50");

    // Selection closes while the confirmed debit is in flight; the finalize barrier must reject.
    jdbc.update(
        "UPDATE market_selections SET status = 'SUSPENDED' WHERE series_id = 'vf-live-toctou'");
    FinalizeStatus finalizeStatus =
        placementTransactionService.finalizeConfirmedWager(
            betId,
            created.placementToken(),
            confirmed.transactionId(),
            confirmed.balanceAfter(),
            context);
    assertThat(finalizeStatus.status()).isEqualTo(BetStatus.REJECTED_REFUND_PENDING);
    assertThat(betStatus(betId)).isEqualTo("REJECTED_REFUND_PENDING");
    Map<String, Object> pendingOutbox = outboxRow(betId);
    assertThat(pendingOutbox.get("operation")).isEqualTo("REFUND");
    assertThat(pendingOutbox.get("refund_reason")).isEqualTo("REJECTED_WAGER");
    assertThat((BigDecimal) pendingOutbox.get("amount")).isEqualByComparingTo("2.50");
    assertThat(pendingOutbox.get("idempotency_key")).isEqualTo("refund:" + betId);
    assertThat(pendingOutbox.get("status")).isEqualTo("PENDING");
    assertThat(ledger(playerId)).extracting(CasinoLedgerRow::type).containsExactly("WAGER");

    assertThat(settlementDispatcher.dispatchOnce()).isGreaterThanOrEqualTo(1);
    assertThat(betStatus(betId)).isEqualTo("REJECTED_REFUNDED");
    assertThat(outboxRow(betId).get("status")).isEqualTo("DONE");
    assertThat(outboxRow(betId).get("completed_at")).isNotNull();
    assertThat(balance(playerId)).isEqualByComparingTo("100.00");
    List<CasinoLedgerRow> after = ledger(playerId);
    assertThat(after).extracting(CasinoLedgerRow::type).containsExactly("WAGER", "REFUND");
    CasinoLedgerRow refund = after.get(1);
    assertThat(refund.refundReason()).isEqualTo("REJECTED_WAGER");
    assertThat(refund.amount()).isEqualByComparingTo("2.50");
    assertThat(refund.balanceAfter()).isEqualByComparingTo("100.00");
    assertThat(refund.gameId()).isEqualTo(WalletGameIds.GAME_ID);
    assertThat(refund.externalReferenceId()).isEqualTo(betId.toString());
    assertThat(refund.idempotencyKey()).isEqualTo("refund:" + betId);

    // Same-key replay against the merged ADR-007 endpoint returns the original receipt (no double
    // credit).
    WalletCreditOutcome replay =
        walletRefundPort.refund(
            playerId, betId, new BigDecimal("2.50"), RefundReason.REJECTED_WAGER, context);
    assertThat(replay).isInstanceOf(WalletCreditOutcome.Succeeded.class);
    WalletCreditOutcome.Succeeded replayReceipt = (WalletCreditOutcome.Succeeded) replay;
    assertThat(replayReceipt.transactionId()).isEqualTo(refund.transactionId());
    assertThat(replayReceipt.balanceAfter()).isEqualByComparingTo(refund.balanceAfter());
    assertThat(balance(playerId)).isEqualByComparingTo("100.00");
    assertThat(ledger(playerId)).hasSize(2);

    // Reusing the active refund key with a conflicting payload is rejected, never double-credited.
    WalletCreditOutcome conflict =
        walletRefundPort.refund(
            playerId, betId, new BigDecimal("2.50"), RefundReason.VOID, context);
    assertThat(conflict)
        .isEqualTo(new WalletCreditOutcome.Rejected(409, "IDEMPOTENCY_KEY_CONFLICT"));
    assertThat(balance(playerId)).isEqualByComparingTo("100.00");
    assertThat(ledger(playerId)).hasSize(2);
  }

  @Test
  @DisplayName(
      "REQ-FB-020: WAGER_UNKNOWN sweeper reconciles a live confirmed debit to automatic REFUND and 404 to FAILED")
  void wagerUnknownSweeperReconcilesLiveLookupAndLateDebitRefund() {
    seedMatch("vf-live-unknown", "OPEN", Instant.now().plusSeconds(300));
    PlaceBetRequest lateRequest =
        new PlaceBetRequest(
            "vf-live-unknown", "1X2", "HOME", new BigDecimal("2.50"), new BigDecimal("2.10"), 1);
    PreCheckResult.Created lateCreated =
        (PreCheckResult.Created)
            placementTransactionService.preCheckAndInsert(
                playerId,
                "live-unknown-key",
                BetPlacementService.requestHash(lateRequest),
                lateRequest);
    UUID lateBetId = lateCreated.bet().id();

    // Simulate a timeout after the real casino WAGER committed: the debit exists in casino.
    WagerOutcome outcome =
        walletWagerPort.wager(
            playerId,
            lateBetId,
            new BigDecimal("2.50"),
            new WalletCallContext("corr-live-unknown", TRACEPARENT, null));
    assertThat(outcome).isInstanceOf(WagerOutcome.Confirmed.class);
    assertThat(balance(playerId)).isEqualByComparingTo("97.50");
    assertThat(
            placementTransactionService.markWagerUnknownFromPending(
                lateBetId, lateCreated.placementToken()))
        .isTrue();
    jdbc.update(
        "UPDATE market_selections SET status = 'CLOSED' WHERE series_id = 'vf-live-unknown'");
    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?", lateBetId);

    assertThat(sweeper.sweepOnce()).isGreaterThanOrEqualTo(1);
    assertThat(betStatus(lateBetId)).isEqualTo("REJECTED_REFUND_PENDING");
    Map<String, Object> pendingOutbox = outboxRow(lateBetId);
    assertThat(pendingOutbox.get("operation")).isEqualTo("REFUND");
    assertThat(pendingOutbox.get("refund_reason")).isEqualTo("REJECTED_WAGER");
    assertThat((BigDecimal) pendingOutbox.get("amount")).isEqualByComparingTo("2.50");
    assertThat(pendingOutbox.get("idempotency_key")).isEqualTo("refund:" + lateBetId);
    // Read-only lookup never re-POSTs /wagers: still exactly one WAGER row in casino.
    assertThat(ledger(playerId)).extracting(CasinoLedgerRow::type).containsExactly("WAGER");

    assertThat(settlementDispatcher.dispatchOnce()).isGreaterThanOrEqualTo(1);
    assertThat(betStatus(lateBetId)).isEqualTo("REJECTED_REFUNDED");
    assertThat(outboxRow(lateBetId).get("status")).isEqualTo("DONE");
    assertThat(balance(playerId)).isEqualByComparingTo("100.00");
    assertThat(ledger(playerId))
        .extracting(CasinoLedgerRow::type)
        .containsExactly("WAGER", "REFUND");
    assertThat(ledger(playerId).get(1).refundReason()).isEqualTo("REJECTED_WAGER");

    // Idempotent sweeper/dispatcher repeats never double-refund or re-accept the terminal bet.
    sweeper.sweepOnce();
    settlementDispatcher.dispatchOnce();
    assertThat(betStatus(lateBetId)).isEqualTo("REJECTED_REFUNDED");
    assertThat(ledger(playerId)).hasSize(2);
    assertThat(balance(playerId)).isEqualByComparingTo("100.00");

    // Confirmed-absent (404 LEDGER_ENTRY_NOT_FOUND from the live lookup) maps to FAILED with no
    // debit.
    seedMatch("vf-live-absent", "OPEN", Instant.now().plusSeconds(300));
    PlaceBetRequest absentRequest =
        new PlaceBetRequest(
            "vf-live-absent", "1X2", "HOME", new BigDecimal("1.25"), new BigDecimal("2.10"), 1);
    PreCheckResult.Created absentCreated =
        (PreCheckResult.Created)
            placementTransactionService.preCheckAndInsert(
                playerId,
                "live-absent-key",
                BetPlacementService.requestHash(absentRequest),
                absentRequest);
    UUID absentBetId = absentCreated.bet().id();
    assertThat(
            placementTransactionService.markWagerUnknownFromPending(
                absentBetId, absentCreated.placementToken()))
        .isTrue();
    jdbc.update(
        "UPDATE bets SET reconcile_next_at = now() - interval '1 second' WHERE id = ?",
        absentBetId);
    sweeper.sweepOnce();
    Map<String, Object> failed =
        jdbc.queryForMap("SELECT status, failure_code FROM bets WHERE id = ?", absentBetId);
    assertThat(failed.get("status")).isEqualTo("FAILED");
    assertThat(failed.get("failure_code")).isEqualTo("WAGER_NOT_COMMITTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM settlement_outbox WHERE bet_id = ?",
                Integer.class,
                absentBetId))
        .isZero();
    assertThat(ledger(playerId)).hasSize(2);
    assertThat(balance(playerId)).isEqualByComparingTo("100.00");
  }

  @Test
  @DisplayName(
      "REQ-FB-021 (VOID) + REQ-FB-022: dispatcher calls live /payouts for WON and /refunds for VOID, never payout for VOID")
  void resultSettlementDispatcherCallsLivePayoutsAndRefunds() throws Exception {
    Instant validUntil = Instant.now().plusSeconds(300);
    seedMatch("vf-live-won", "OPEN", validUntil);
    seedMatch("vf-live-void", "OPEN", validUntil);
    String jwt = playerJwt(playerId);

    MvcResult wonResult = place(jwt, "live-won-key", betBody("vf-live-won", "1.00"));
    assertThat(wonResult.getResponse().getStatus()).isEqualTo(201);
    JsonNode wonBody = JSON.readTree(wonResult.getResponse().getContentAsString());
    assertThat(wonBody.get("status").asString()).isEqualTo("OPEN");
    UUID wonBetId = UUID.fromString(wonBody.get("betId").asString());

    MvcResult voidResult = place(jwt, "live-void-key", betBody("vf-live-void", "2.00"));
    assertThat(voidResult.getResponse().getStatus()).isEqualTo(201);
    JsonNode voidBody = JSON.readTree(voidResult.getResponse().getContentAsString());
    assertThat(voidBody.get("status").asString()).isEqualTo("OPEN");
    UUID voidBetId = UUID.fromString(voidBody.get("betId").asString());

    // Both real WAGER debits are committed in casino.
    assertThat(balance(playerId)).isEqualByComparingTo("97.00");
    assertThat(ledger(playerId))
        .extracting(CasinoLedgerRow::type, CasinoLedgerRow::externalReferenceId)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("WAGER", wonBetId.toString()),
            org.assertj.core.groups.Tuple.tuple("WAGER", voidBetId.toString()));

    resultEvent("vf-live-won", 3, "HOME", "WON");
    resultEvent("vf-live-void", 3, "HOME", "VOID");

    assertThat(betStatus(wonBetId)).isEqualTo("SETTLED_WIN_PAYOUT_PENDING");
    assertThat(betStatus(voidBetId)).isEqualTo("SETTLED_VOID_REFUND_PENDING");
    Map<String, Object> wonOutbox = outboxRow(wonBetId);
    assertThat(wonOutbox.get("operation")).isEqualTo("PAYOUT");
    assertThat((BigDecimal) wonOutbox.get("amount")).isEqualByComparingTo("2.10");
    assertThat(wonOutbox.get("idempotency_key")).isEqualTo("payout:" + wonBetId);
    Map<String, Object> voidOutbox = outboxRow(voidBetId);
    assertThat(voidOutbox.get("operation")).isEqualTo("REFUND");
    assertThat(voidOutbox.get("refund_reason")).isEqualTo("VOID");
    assertThat((BigDecimal) voidOutbox.get("amount")).isEqualByComparingTo("2.00");
    assertThat(voidOutbox.get("idempotency_key")).isEqualTo("refund:" + voidBetId);
    // RESULT ingestion itself performs zero wallet HTTP: casino ledger still only has two WAGERs.
    assertThat(ledger(playerId)).hasSize(2);

    assertThat(settlementDispatcher.dispatchOnce()).isGreaterThanOrEqualTo(2);
    assertThat(betStatus(wonBetId)).isEqualTo("SETTLED_WON");
    assertThat(betStatus(voidBetId)).isEqualTo("SETTLED_VOID");
    assertThat(outboxRow(wonBetId).get("status")).isEqualTo("DONE");
    assertThat(outboxRow(voidBetId).get("status")).isEqualTo("DONE");
    assertThat(balance(playerId)).isEqualByComparingTo("101.10");

    List<CasinoLedgerRow> finalLedger = ledger(playerId);
    assertThat(finalLedger)
        .filteredOn(row -> wonBetId.toString().equals(row.externalReferenceId()))
        .extracting(CasinoLedgerRow::type, CasinoLedgerRow::amount)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("WAGER", new BigDecimal("1.00")),
            org.assertj.core.groups.Tuple.tuple("PAYOUT", new BigDecimal("2.10")));
    List<CasinoLedgerRow> voidRows =
        finalLedger.stream()
            .filter(row -> voidBetId.toString().equals(row.externalReferenceId()))
            .toList();
    assertThat(voidRows)
        .extracting(CasinoLedgerRow::type, CasinoLedgerRow::amount)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("WAGER", new BigDecimal("2.00")),
            org.assertj.core.groups.Tuple.tuple("REFUND", new BigDecimal("2.00")));
    assertThat(voidRows.get(1).refundReason()).isEqualTo("VOID");
    assertThat(voidRows.get(1).idempotencyKey()).isEqualTo("refund:" + voidBetId);
    assertThat(
            finalLedger.stream()
                .noneMatch(row ->
                    "PAYOUT".equals(row.type())
                        && voidBetId.toString().equals(row.externalReferenceId())))
        .isTrue();
    assertThat(
            finalLedger.stream()
                .noneMatch(row ->
                    "REFUND".equals(row.type())
                        && wonBetId.toString().equals(row.externalReferenceId())))
        .isTrue();

    // Replaying the dispatcher is a no-op against the live ledger (no duplicate PAYOUT/REFUND).
    assertThat(settlementDispatcher.dispatchOnce()).isZero();
    assertThat(ledger(playerId)).hasSize(4);
    assertThat(balance(playerId)).isEqualByComparingTo("101.10");
  }

  private static Path repoRoot() {
    Path dir = Path.of("").toAbsolutePath();
    for (int depth = 0; depth < 10 && dir != null; depth++) {
      if (Files.isDirectory(dir.resolve("casino/backend"))
          && Files.isDirectory(dir.resolve("virtual-sports/football"))) {
        return dir;
      }
      dir = dir.getParent();
    }
    // Gradle test working directory is module-based; resolve from the module path relative to cwd.
    Path fallback = Path.of("../../../../..").toAbsolutePath().normalize();
    if (Files.isDirectory(fallback.resolve("casino/backend"))) {
      return fallback;
    }
    throw new IllegalStateException(
        "Cannot locate repository root from " + Path.of("").toAbsolutePath());
  }

  private static Path resolveCasinoJar() {
    String configured = System.getProperty("casino.live.jar");
    if (configured == null || configured.isBlank()) {
      configured = System.getenv("CASINO_LIVE_JAR");
    }
    if (configured != null && !configured.isBlank()) {
      Path path = Path.of(configured).toAbsolutePath();
      if (!Files.isRegularFile(path)) {
        throw new IllegalStateException("CASINO_LIVE_JAR does not exist: " + path);
      }
      return path;
    }
    Path libs = repoRoot().resolve("casino/backend/build/libs");
    if (Files.isDirectory(libs)) {
      try (Stream<Path> files = Files.list(libs)) {
        List<Path> candidates =
            new ArrayList<>(
                files
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                      String name = path.getFileName().toString();
                      return name.endsWith(".jar")
                          && !name.endsWith("-plain.jar")
                          && !name.contains("-sources")
                          && !name.contains("-javadoc");
                    })
                    .toList());
        if (!candidates.isEmpty()) {
          candidates.sort(
              Comparator.comparingLong((Path path) -> path.toFile().lastModified())
                  .thenComparing(path -> path.getFileName().toString()));
          return candidates.get(candidates.size() - 1);
        }
      } catch (IOException ex) {
        throw new IllegalStateException("Cannot inspect " + libs, ex);
      }
    }
    throw new IllegalStateException(
        "casino backend bootJar not found under "
            + libs
            + "; build it with (cd casino/backend && ./gradlew bootJar) or set CASINO_LIVE_JAR");
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      socket.setReuseAddress(true);
      return socket.getLocalPort();
    } catch (IOException ex) {
      throw new IllegalStateException("No free local port for live casino", ex);
    }
  }

  private record CasinoLedgerRow(
      UUID transactionId,
      String type,
      BigDecimal amount,
      BigDecimal balanceAfter,
      String refundReason,
      String gameId,
      String externalReferenceId,
      String idempotencyKey) {}

  private static final class LiveCasino implements AutoCloseable {
    private final PostgreSQLContainer<?> database;
    private final KeyPair serviceKey;
    private final Process process;
    private final String baseUrl;
    private final Path logFile;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private LiveCasino(
        PostgreSQLContainer<?> database,
        KeyPair serviceKey,
        Process process,
        String baseUrl,
        Path logFile) {
      this.database = database;
      this.serviceKey = serviceKey;
      this.process = process;
      this.baseUrl = baseUrl;
      this.logFile = logFile;
    }

    static LiveCasino start() {
      PostgreSQLContainer<?> database =
          new PostgreSQLContainer<>("postgres:16-alpine")
              .withDatabaseName("casino_live")
              .withUsername("casino_live")
              .withPassword("casino_live");
      database.start();
      KeyPair serviceKey = TestKeys.rsa();
      int port = freePort();
      String baseUrl = "http://127.0.0.1:" + port;
      String publicKeyBase64 =
          Base64.getEncoder().encodeToString(serviceKey.getPublic().getEncoded());
      Map<String, Object> clientConfig = new LinkedHashMap<>();
      clientConfig.put("keys", Map.of(SERVICE_KID, publicKeyBase64));
      clientConfig.put("allowed-game-ids", List.of("virtual-football"));
      Map<String, Object> appConfig =
          Map.of(
              "casino",
              Map.of(
                  "security",
                  Map.of(
                      "internal-services",
                      Map.of("clients", Map.of("virtual-football", clientConfig)))));
      String springJson = JSON.writeValueAsString(appConfig);
      Path logFile = null;
      LiveCasino live = null;
      try {
        logFile = Files.createTempFile("casino-live-adr007-", ".log");
        Path jar = resolveCasinoJar();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder =
            new ProcessBuilder(
                javaBin,
                "-jar",
                jar.toString(),
                "--spring.profiles.active=dev",
                "--server.port=" + port,
                "--logging.level.root=WARN");
        builder.directory(repoRoot().toFile());
        builder.environment().put("DB_URL", database.getJdbcUrl());
        builder.environment().put("DB_USER", database.getUsername());
        builder.environment().put("DB_PASSWORD", database.getPassword());
        builder.environment().put("SPRING_APPLICATION_JSON", springJson);
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());
        Process process = builder.start();
        live = new LiveCasino(database, serviceKey, process, baseUrl, logFile);
        Runtime.getRuntime()
            .addShutdownHook(new Thread(live::close, "casino-live-adr007-shutdown"));
        live.awaitReady();
        return live;
      } catch (IOException ex) {
        cleanupFailedStart(live, database, logFile);
        throw new IllegalStateException("Unable to start live casino backend", ex);
      } catch (RuntimeException ex) {
        cleanupFailedStart(live, database, logFile);
        throw ex;
      }
    }

    private static void cleanupFailedStart(
        LiveCasino live, PostgreSQLContainer<?> database, Path logFile) {
      if (live != null) {
        live.close();
      } else {
        try {
          database.stop();
        } catch (RuntimeException ignored) {
          // best-effort container cleanup
        }
      }
      if (logFile != null) {
        try {
          Files.deleteIfExists(logFile);
        } catch (IOException ignored) {
          // best-effort log cleanup
        }
      }
    }

    String baseUrl() {
      return baseUrl;
    }

    String servicePrivateKeyBase64() {
      return Base64.getEncoder().encodeToString(serviceKey.getPrivate().getEncoded());
    }

    private void awaitReady() {
      HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
      long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
      while (System.nanoTime() < deadline) {
        if (!process.isAlive()) {
          throw new IllegalStateException(
              "Live casino backend exited early with code "
                  + process.exitValue()
                  + "; log="
                  + logFile
                  + "\n"
                  + tailLog());
        }
        try {
          HttpResponse<String> response =
              client.send(
                  HttpRequest.newBuilder(URI.create(baseUrl + "/actuator/health"))
                      .timeout(Duration.ofSeconds(2))
                      .GET()
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
          if (response.statusCode() == 200) {
            return;
          }
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while waiting for live casino", ex);
        } catch (IOException ignored) {
          // retry until deadline
        }
        try {
          Thread.sleep(500);
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while waiting for live casino", ex);
        }
      }
      throw new IllegalStateException(
          "Timed out waiting for live casino at "
              + baseUrl
              + "; log="
              + logFile
              + "\n"
              + tailLog());
    }

    private String tailLog() {
      try {
        List<String> lines = Files.readAllLines(logFile);
        int from = Math.max(0, lines.size() - 80);
        return String.join("\n", lines.subList(from, lines.size()));
      } catch (IOException ex) {
        return "(log unreadable: " + ex.getMessage() + ")";
      }
    }

    void seedPlayer(UUID playerId, BigDecimal startingBalance) {
      String email = "live-" + playerId + "@example.test";
      String username = "live" + playerId.toString().replace("-", "").substring(0, 24);
      try (Connection connection = open()) {
        try (PreparedStatement ps =
            connection.prepareStatement(
                "INSERT INTO players (id, first_name, last_name, date_of_birth, address_line1,"
                    + " city, postcode, country, email, username, password_hash, status,"
                    + " failed_login_attempts, created_at)"
                    + " VALUES (?, 'Live', 'Tester', DATE '1990-01-01', '1 Test Street',"
                    + " 'Testville', 'AB1 2CD', 'GB', ?, ?, 'x', 'ACTIVE', 0, now())")) {
          ps.setObject(1, playerId);
          ps.setString(2, email);
          ps.setString(3, username);
          ps.executeUpdate();
        }
        try (PreparedStatement ps =
            connection.prepareStatement(
                "INSERT INTO wallets (id, player_id, balance, currency, version, updated_at)"
                    + " VALUES (?, ?, ?, 'PLAY', 0, now())")) {
          ps.setObject(1, UUID.randomUUID());
          ps.setObject(2, playerId);
          ps.setBigDecimal(3, startingBalance);
          ps.executeUpdate();
        }
      } catch (Exception ex) {
        throw new IllegalStateException("Unable to seed live casino player", ex);
      }
    }

    BigDecimal balance(UUID playerId) {
      try (Connection connection = open();
          PreparedStatement ps =
              connection.prepareStatement("SELECT balance FROM wallets WHERE player_id = ?")) {
        ps.setObject(1, playerId);
        try (ResultSet rs = ps.executeQuery()) {
          if (!rs.next()) {
            throw new IllegalStateException("No casino wallet found for player " + playerId);
          }
          return rs.getBigDecimal(1);
        }
      } catch (Exception ex) {
        throw new IllegalStateException("Unable to read live casino balance", ex);
      }
    }

    List<CasinoLedgerRow> ledger(UUID playerId) {
      List<CasinoLedgerRow> rows = new ArrayList<>();
      try (Connection connection = open();
          PreparedStatement ps =
              connection.prepareStatement(
                  "SELECT le.id, le.type, le.amount, le.balance_after, le.refund_reason,"
                      + " le.game_id, le.external_reference_id, le.idempotency_key"
                      + " FROM ledger_entries le JOIN wallets w ON w.id = le.wallet_id"
                      + " WHERE w.player_id = ? ORDER BY le.created_at ASC, le.id ASC")) {
        ps.setObject(1, playerId);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            rows.add(
                new CasinoLedgerRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("type"),
                    rs.getBigDecimal("amount"),
                    rs.getBigDecimal("balance_after"),
                    rs.getString("refund_reason"),
                    rs.getString("game_id"),
                    rs.getString("external_reference_id"),
                    rs.getString("idempotency_key")));
          }
        }
      } catch (Exception ex) {
        throw new IllegalStateException("Unable to read live casino ledger", ex);
      }
      return rows;
    }

    private Connection open() throws Exception {
      return DriverManager.getConnection(
          database.getJdbcUrl(), database.getUsername(), database.getPassword());
    }

    @Override
    public void close() {
      if (!closed.compareAndSet(false, true)) {
        return;
      }
      try {
        process.destroy();
        if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
          process.destroyForcibly();
        }
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        process.destroyForcibly();
      } finally {
        try {
          database.stop();
        } catch (RuntimeException ignored) {
          // best-effort cleanup in shutdown hook
        }
      }
    }
  }
}
