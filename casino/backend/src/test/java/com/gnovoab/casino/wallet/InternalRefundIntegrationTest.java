package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.InternalRefundAuditFilter;
import com.gnovoab.casino.shared.security.InternalSecurityTestTokens;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import com.gnovoab.casino.wallet.service.WalletTransactionService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
@DisplayName("Internal REFUND Integration Tests (ADR-007, REQ-FB-019/021, TM-H2/H4/M1/M3)")
class InternalRefundIntegrationTest {

  private static final String GAME_ID = "virtual-football";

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
  @DisplayName("Happy path: ACTIVE full VOID and partial REJECTED_WAGER refunds credit wallet")
  void happyPathRefundsCreditWallet() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "bet-void", "wager:bet-void", "5.00");

    mockMvc
        .perform(
            mutate(
                player.getId(),
                "refunds",
                "refund:bet-void",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-void\",\"reason\":\"VOID\"}"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().exists("RateLimit-Limit"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(jsonPath("$.type").value("REFUND"))
        .andExpect(jsonPath("$.amount").value(5.00))
        .andExpect(jsonPath("$.balanceAfter").value(100.00))
        .andExpect(jsonPath("$.gameId").value(GAME_ID))
        .andExpect(jsonPath("$.externalReferenceId").value("bet-void"))
        .andExpect(jsonPath("$.refundReason").doesNotExist());

    List<LedgerEntry> refunds =
        ledgerEntryRepository.findAll().stream()
            .filter(entry -> entry.getType() == TransactionType.REFUND)
            .toList();
    assertThat(refunds).hasSize(1);
    assertThat(refunds.getFirst().getRefundReason()).isEqualTo("VOID");
    assertThat(refunds.getFirst().getAmount()).isEqualByComparingTo("5.00");
    assertThat(refunds.getFirst().getGameId()).isEqualTo(GAME_ID);
    assertThat(refunds.getFirst().getExternalReferenceId()).isEqualTo("bet-void");
    assertThat(
            meterRegistry
                .get("casino.wallet.game_transactions.total")
                .tags(
                    "operation",
                    "REFUND",
                    "outcome",
                    "settled",
                    "game_id",
                    GAME_ID,
                    "caller_service",
                    "slot-engine")
                .counter()
                .count())
        .isGreaterThanOrEqualTo(1.0);
    assertNoPiiMetrics(player.getId(), "bet-void");

    // Partial refund accepted, remainder permanently forfeited; re-attempt conflicts.
    wager(player.getId(), "bet-partial", "wager:bet-partial", "5.00");
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "refunds",
                "refund:bet-partial",
                "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-partial\",\"reason\":\"REJECTED_WAGER\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(97.50));
    assertThat(
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getType() == TransactionType.REFUND)
                .filter(entry -> "bet-partial".equals(entry.getExternalReferenceId()))
                .findFirst()
                .orElseThrow()
                .getRefundReason())
        .isEqualTo("REJECTED_WAGER");
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "refunds",
                "refund:bet-partial-2",
                "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-partial\",\"reason\":\"REJECTED_WAGER\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(97.50));
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "refunds",
                "refund:bet-partial-3",
                "{\"amount\":1.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-partial\",\"reason\":\"REJECTED_WAGER\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));
  }

  @Test
  @DisplayName("Accepted HTTP REFUND emits exactly one combined audit record (no filter duplicate)")
  void acceptedRefundEmitsExactlyOneAudit() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "bet-audit-ok", "wager:bet-audit-ok", "5.00");
    Logger serviceLogger = (Logger) LoggerFactory.getLogger(WalletTransactionService.class);
    Logger auditLogger = (Logger) LoggerFactory.getLogger(InternalRefundAuditFilter.class);
    ListAppender<ILoggingEvent> appender = attachAuditAppender(serviceLogger, auditLogger);
    try {
      appender.list.clear();
      mockMvc
          .perform(
              mutate(
                  player.getId(),
                  "refunds",
                  "refund:bet-audit-ok",
                  "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-audit-ok\",\"reason\":\"VOID\"}"))
          .andExpect(status().isOk());
      List<JsonNode> audits = auditEvents(appender);
      assertThat(audits).hasSize(1);
      JsonNode audit = audits.getFirst();
      assertAllowlistedRefundAudit(audit);
      assertThat(audit.get("transactionType").asText()).isEqualTo("REFUND");
      assertThat(audit.get("refundReason").asText()).isEqualTo("VOID");
      assertThat(audit.get("outcome").asText()).isEqualTo("settled");
      assertThat(audit.get("gameId").asText()).isEqualTo(GAME_ID);
      assertThat(audit.get("externalReferenceId").asText()).isEqualTo("bet-audit-ok");
      assertThat(audit.get("transactionId").isTextual()).isTrue();
      assertThat(rawAuditMessages(appender))
          .allSatisfy(
              message -> assertThat(message).doesNotContain("Bearer").doesNotContain("Jane"));
    } finally {
      detachAuditAppender(appender, serviceLogger, auditLogger);
    }
  }

  @Test
  @DisplayName(
      "Pre-service HTTP REFUND rejections emit exactly one sanitized audit each (400/403/413)")
  void preServiceRejectionsEmitExactlyOneSanitizedAudit() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    String playerId = player.getId().toString();
    String token =
        InternalSecurityTestTokens.validServiceToken(InternalWalletTestSupport.CLOCK.instant());
    Logger serviceLogger = (Logger) LoggerFactory.getLogger(WalletTransactionService.class);
    Logger auditLogger = (Logger) LoggerFactory.getLogger(InternalRefundAuditFilter.class);
    ListAppender<ILoggingEvent> appender = attachAuditAppender(serviceLogger, auditLogger);
    try {
      String base = "/v1/internal/wallets/" + playerId + "/refunds";
      String validBody =
          "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-audit\",\"reason\":\"VOID\"}";
      assertSanitizedRejection(
          appender,
          token,
          playerId,
          post(base)
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
              .header("Idempotency-Key", "refund:audit-400")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-audit\",\"reason\":\"BONUS\"}"),
          400,
          "validation_error",
          "BONUS",
          "virtual-football");
      assertSanitizedRejection(
          appender,
          token,
          playerId,
          post(base)
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
              .header("Idempotency-Key", "refund:audit-amt")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  "{\"amount\":0.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-audit\",\"reason\":\"VOID\"}"),
          400,
          "validation_error",
          "0.00",
          "virtual-football");
      assertSanitizedRejection(
          appender,
          token,
          playerId,
          post(base)
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
              .header("Idempotency-Key", "bad key with space")
              .contentType(MediaType.APPLICATION_JSON)
              .content(validBody),
          400,
          "validation_error",
          "bad key with space",
          "virtual-football");
      assertSanitizedRejection(
          appender,
          token,
          playerId,
          post(base)
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
              .header("Idempotency-Key", "refund:audit-403")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"bet-audit\",\"reason\":\"VOID\"}"),
          403,
          "game_access_denied",
          "blackjack",
          "bet-audit");
      assertSanitizedRejection(
          appender,
          token,
          playerId,
          post(base)
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
              .header("Idempotency-Key", "refund:audit-413")
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"padding\":\"SENSITIVE-BODY-MARKER" + "x".repeat(8200) + "\"}"),
          413,
          "payload_too_large",
          "SENSITIVE-BODY-MARKER",
          "virtual-football");
    } finally {
      detachAuditAppender(appender, serviceLogger, auditLogger);
    }
  }

  @Test
  @DisplayName(
      "Tier 1 and Tier 2 >24h replay include reason in hash; mismatches and key reuse conflict")
  void replayAndHashReason() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "bet-replay", "wager:bet-replay", "5.00");
    String body =
        "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-replay\",\"reason\":\"VOID\"}";
    MvcResult first =
        mockMvc
            .perform(mutate(player.getId(), "refunds", "refund:bet-replay", body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.balanceAfter").value(100.00))
            .andReturn();
    String txId =
        objectMapper
            .readTree(first.getResponse().getContentAsString())
            .get("transactionId")
            .asText();

    // Tier 1 within 24h.
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(23)));
    mockMvc
        .perform(mutate(player.getId(), "refunds", "refund:bet-replay", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(100.00));

    // Active key reuse with different reason conflicts (Tier 1 hash includes reason).
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "refunds",
                "refund:bet-replay",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-replay\",\"reason\":\"REJECTED_WAGER\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    // Reusing WAGER key for refund conflicts.
    mockMvc
        .perform(mutate(player.getId(), "refunds", "wager:bet-replay", body))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    // Tier 2 after 24h purge and after 48h window: replay succeeds regardless of status/window.
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(49)));
    idempotencyRecordRepository.deleteAll();
    mockMvc
        .perform(mutate(player.getId(), "refunds", "refund:bet-replay", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactionId").value(txId))
        .andExpect(jsonPath("$.balanceAfter").value(100.00));
    long ledgerCount = ledgerEntryRepository.count();
    assertThat(ledgerCount).isEqualTo(2);
    assertThat(idempotencyRecordRepository.count()).isZero();
    assertThat(walletRepository.findByPlayerId(player.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");

    // Same existing refund with different reason after purge conflicts.
    mockMvc
        .perform(
            mutate(
                player.getId(),
                "refunds",
                "refund:bet-replay-other",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-replay\",\"reason\":\"REJECTED_WAGER\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));
  }

  @Test
  @DisplayName(
      "Cap breach, game mismatch, unbacked wager, window expiry, and self-excluded success")
  void refundPreconditionsAndWindow() throws Exception {
    Player active = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(active.getId(), "bet-cap", "wager:bet-cap", "5.00");
    mockMvc
        .perform(
            mutate(
                active.getId(),
                "refunds",
                "refund:bet-cap",
                "{\"amount\":5.01,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-cap\",\"reason\":\"VOID\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("REFUND_EXCEEDS_WAGER"));
    assertThat(anomalyCount("refund_exceeds_wager")).isGreaterThanOrEqualTo(1.0);
    assertThat(walletRepository.findByPlayerId(active.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");

    // Cross-game mismatch (authorized games: classic-3reel and fruit-5reel).
    wager(active.getId(), "bet-game", "wager:bet-game", "2.50");
    mockMvc
        .perform(
            mutate(
                active.getId(),
                "refunds",
                "refund:bet-game",
                "{\"amount\":2.50,\"gameId\":\"fruit-5reel\",\"externalReferenceId\":\"bet-game\",\"reason\":\"VOID\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("GAME_MISMATCH"));
    assertThat(anomalyCount("game_mismatch")).isGreaterThanOrEqualTo(1.0);

    // Unbacked refund.
    mockMvc
        .perform(
            mutate(
                active.getId(),
                "refunds",
                "refund:bet-missing",
                "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-missing\",\"reason\":\"VOID\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("WAGER_NOT_FOUND"));
    assertThat(anomalyCount("wager_not_found")).isGreaterThanOrEqualTo(1.0);

    // ACTIVE has no elapsed-time window even for an old wager.
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(200)));
    wager(active.getId(), "bet-old-active", "wager:bet-old-active", "2.50");
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(260)));
    mockMvc
        .perform(
            mutate(
                active.getId(),
                "refunds",
                "refund:bet-old-active",
                "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-old-active\",\"reason\":\"VOID\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(92.50));
  }

  @Test
  @DisplayName("SELF_EXCLUDED exact 48h boundary succeeds with anomaly; 1s past rejects 422")
  void selfExcludedWindowBoundary() throws Exception {
    Player boundaryPlayer = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(boundaryPlayer.getId(), "bet-boundary", "wager:bet-boundary", "5.00");
    exclude(boundaryPlayer.getId());
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(48)));
    double before = refundAnomalyCount("self_excluded_refund");
    mockMvc
        .perform(
            mutate(
                boundaryPlayer.getId(),
                "refunds",
                "refund:bet-boundary",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-boundary\",\"reason\":\"VOID\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(100.00));
    assertThat(refundAnomalyCount("self_excluded_refund")).isGreaterThan(before);
    assertThat(playerRepository.findById(boundaryPlayer.getId()).orElseThrow().getStatus())
        .isEqualTo(PlayerStatus.SELF_EXCLUDED);

    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    Player expiredPlayer = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(expiredPlayer.getId(), "bet-expired", "wager:bet-expired", "5.00");
    exclude(expiredPlayer.getId());
    InternalWalletTestSupport.CLOCK.setInstant(
        InternalWalletTestSupport.BASE.plus(Duration.ofHours(48)).plusSeconds(1));
    mockMvc
        .perform(
            mutate(
                expiredPlayer.getId(),
                "refunds",
                "refund:bet-expired",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-expired\",\"reason\":\"VOID\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("REFUND_WINDOW_EXPIRED"));
    assertThat(anomalyCount("window_expired")).isGreaterThanOrEqualTo(1.0);
    assertThat(walletRepository.findByPlayerId(expiredPlayer.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  @Test
  @DisplayName(
      "PAYOUT and REFUND are mutually exclusive in both directions with SETTLEMENT_CONFLICT")
  void mutualExclusionPayoutVsRefund() throws Exception {
    Player payoutFirst = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(payoutFirst.getId(), "bet-payout", "wager:bet-payout", "5.00");
    mockMvc
        .perform(
            mutate(
                payoutFirst.getId(),
                "payouts",
                "payout:bet-payout",
                "{\"amount\":10.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-payout\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(105.00));
    mockMvc
        .perform(
            mutate(
                payoutFirst.getId(),
                "refunds",
                "refund:bet-payout",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-payout\",\"reason\":\"VOID\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_CONFLICT"));
    assertThat(anomalyCount("settlement_conflict")).isGreaterThanOrEqualTo(1.0);
    assertThat(walletRepository.findByPlayerId(payoutFirst.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("105.00");

    Player refundFirst = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(refundFirst.getId(), "bet-refund", "wager:bet-refund", "5.00");
    mockMvc
        .perform(
            mutate(
                refundFirst.getId(),
                "refunds",
                "refund:bet-refund",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-refund\",\"reason\":\"REJECTED_WAGER\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(100.00));
    mockMvc
        .perform(
            mutate(
                refundFirst.getId(),
                "payouts",
                "payout:bet-refund",
                "{\"amount\":10.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-refund\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_CONFLICT"));
    assertThat(walletRepository.findByPlayerId(refundFirst.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
    UUID refundFirstWalletId =
        walletRepository.findByPlayerId(refundFirst.getId()).orElseThrow().getId();
    assertThat(
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getWalletId().equals(refundFirstWalletId))
                .filter(entry -> entry.getType() == TransactionType.PAYOUT)
                .count())
        .isZero();
  }

  @Test
  @DisplayName(
      "Auth, pre-DB game denial, validation, payload cap, lookup scope, and deposit isolation")
  void authValidationCapLookupAndIsolation() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "bet-auth", "wager:bet-auth", "5.00");
    long ledgerCount = ledgerEntryRepository.count();

    // Pre-DB 403 for unauthorized gameId, identical for existing/missing player.
    MvcResult existing =
        mockMvc
            .perform(
                mutate(
                    player.getId(),
                    "refunds",
                    "refund:bet-auth",
                    "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}"))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"))
            .andReturn();
    MvcResult missing =
        mockMvc
            .perform(
                mutate(
                    UUID.randomUUID(),
                    "refunds",
                    "refund:bet-auth",
                    "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}"))
            .andExpect(status().isForbidden())
            .andReturn();
    assertThat(objectMapper.readTree(missing.getResponse().getContentAsString()))
        .isEqualTo(objectMapper.readTree(existing.getResponse().getContentAsString()));

    // Player JWT and unauthenticated rejected 401 with no CORS.
    String playerToken = jwtService.issueAccessToken(player.getId(), player.getUsername());
    for (MockHttpServletRequestBuilder request :
        new MockHttpServletRequestBuilder[] {
          post("/v1/internal/wallets/" + player.getId() + "/refunds")
              .header(HttpHeaders.AUTHORIZATION, "Bearer " + playerToken)
              .header("Idempotency-Key", "refund:bet-auth")
              .header(HttpHeaders.ORIGIN, "http://localhost:5173")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}"),
          post("/v1/internal/wallets/" + player.getId() + "/refunds")
              .header("Idempotency-Key", "refund:bet-auth")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}")
        }) {
      mockMvc
          .perform(request)
          .andExpect(status().isUnauthorized())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
          .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    // Malformed/validation failures return leak-free 400 VALIDATION_ERROR.
    String token =
        InternalSecurityTestTokens.validServiceToken(InternalWalletTestSupport.CLOCK.instant());
    String validBody =
        "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}";
    String[] invalidBodies = {
      "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\"}",
      "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"void\"}",
      "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"BONUS\"}",
      "{\"amount\":0.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}",
      "{\"amount\":1.999,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}",
      "{\"amount\":100000000000000000.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}",
      "{\"amount\":2.50,\"gameId\":\"Classic-3Reel\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\"}",
      "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bad space\",\"reason\":\"VOID\"}",
      "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-auth\",\"reason\":\"VOID\",\"extra\":\"x\"}"
    };
    for (String body : invalidBodies) {
      mockMvc
          .perform(
              post("/v1/internal/wallets/" + player.getId() + "/refunds")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", "refund:bet-auth")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isBadRequest())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
          .andExpect(
              content()
                  .string(
                      org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("extra"))));
    }
    mockMvc
        .perform(
            post("/v1/internal/wallets/not-a-uuid/refunds")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "refund:bet-auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("not-a-uuid"))));
    for (String key : new String[] {"short", "bad key with space"}) {
      mockMvc
          .perform(
              post("/v1/internal/wallets/" + player.getId() + "/refunds")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", key)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(validBody))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + player.getId() + "/refunds")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

    // > 8 KB body returns 413 PAYLOAD_TOO_LARGE before deserialization.
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + player.getId() + "/refunds")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "refund:bet-auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"padding\":\"" + "x".repeat(8200) + "\"}"))
        .andExpect(status().isPayloadTooLarge())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE"));

    // Lookup remains WAGER | PAYOUT only (D10): REFUND rejected 400.
    mockMvc
        .perform(
            get("/v1/internal/wallets/" + player.getId() + "/ledger-entries")
                .queryParam("externalReferenceId", "bet-auth")
                .queryParam("type", "REFUND")
                .queryParam("gameId", GAME_ID)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

    // DEPOSIT isolation: player deposit still works after refund contract.
    Player depositPlayer = savePlayer(PlayerStatus.ACTIVE, "0.00");
    String playerDepositToken =
        jwtService.issueAccessToken(depositPlayer.getId(), depositPlayer.getUsername());
    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + playerDepositToken)
                .header("Idempotency-Key", "deposit-refund-iso")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10.00}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.type").value("DEPOSIT"))
        .andExpect(jsonPath("$.balanceAfter").value(10.00));
    assertThat(ledgerEntryRepository.count()).isEqualTo(ledgerCount + 1);
  }

  @Test
  @DisplayName("Lock timeout returns 503 with clean rollback; retry same key succeeds")
  void lockTimeoutRollsBackAndRetrySucceeds() throws Exception {
    Player player = savePlayer(PlayerStatus.ACTIVE, "100.00");
    wager(player.getId(), "bet-lock", "wager:bet-lock", "5.00");
    long idempotencyCountBefore = idempotencyRecordRepository.count();
    String body =
        "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-lock\",\"reason\":\"VOID\"}";
    try (LockHolder holder =
        holdLock("SELECT id FROM wallets WHERE player_id = ? FOR UPDATE", player.getId())) {
      mockMvc
          .perform(mutate(player.getId(), "refunds", "refund:bet-lock", body))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
    }
    assertThat(
            ledgerEntryRepository.findAll().stream()
                .filter(entry -> entry.getType() == TransactionType.REFUND)
                .count())
        .isZero();
    assertThat(idempotencyRecordRepository.count()).isEqualTo(idempotencyCountBefore);
    mockMvc
        .perform(mutate(player.getId(), "refunds", "refund:bet-lock", body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(100.00));
  }

  @Test
  @DisplayName("Unknown player returns 404 PLAYER_NOT_FOUND")
  void unknownPlayerReturns404() throws Exception {
    mockMvc
        .perform(
            mutate(
                UUID.randomUUID(),
                "refunds",
                "refund:missing-player",
                "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"bet-missing\",\"reason\":\"VOID\"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));
  }

  private void assertSanitizedRejection(
      ListAppender<ILoggingEvent> appender,
      String token,
      String playerId,
      MockHttpServletRequestBuilder request,
      int expectedStatus,
      String expectedOutcome,
      String rejectedValue,
      String rejectedGameId)
      throws Exception {
    appender.list.clear();
    mockMvc
        .perform(request)
        .andExpect(status().is(expectedStatus))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    List<JsonNode> audits = auditEvents(appender);
    assertThat(audits).hasSize(1);
    JsonNode audit = audits.getFirst();
    assertAllowlistedRefundAudit(audit);
    assertThat(audit.get("serviceId").asText()).isEqualTo("slot-engine");
    assertThat(audit.get("gameId").asText()).isEqualTo("invalid");
    assertThat(audit.get("externalReferenceId").isNull()).isTrue();
    assertThat(audit.get("transactionId").isNull()).isTrue();
    assertThat(audit.get("transactionType").asText()).isEqualTo("REFUND");
    assertThat(audit.get("refundReason").asText()).isEqualTo("invalid");
    assertThat(audit.get("outcome").asText()).isEqualTo(expectedOutcome);
    assertThat(audit.get("settledWhileSelfExcluded").asBoolean()).isFalse();
    assertThat(rawAuditMessages(appender))
        .allSatisfy(message -> {
          assertThat(message)
              .doesNotContain(token)
              .doesNotContain("Bearer")
              .doesNotContain(playerId)
              .doesNotContain("Jane")
              .doesNotContain("Doe")
              .doesNotContain("example.com");
          if (rejectedValue != null) {
            assertThat(message).doesNotContain(rejectedValue);
          }
          if (rejectedGameId != null) {
            assertThat(message).doesNotContain(rejectedGameId);
          }
        });
  }

  private static ListAppender<ILoggingEvent> attachAuditAppender(Logger... loggers) {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(loggers[0].getLoggerContext());
    appender.start();
    for (Logger logger : loggers) {
      logger.addAppender(appender);
    }
    return appender;
  }

  private static void detachAuditAppender(ListAppender<ILoggingEvent> appender, Logger... loggers) {
    for (Logger logger : loggers) {
      logger.detachAppender(appender);
    }
    appender.stop();
  }

  private static List<JsonNode> auditEvents(ListAppender<ILoggingEvent> appender) throws Exception {
    List<JsonNode> audits = new ArrayList<>();
    for (ILoggingEvent event : appender.list) {
      String message = event.getFormattedMessage();
      if (message.startsWith("{")) {
        audits.add(new ObjectMapper().readTree(message));
      }
    }
    return audits;
  }

  private static List<String> rawAuditMessages(ListAppender<ILoggingEvent> appender) {
    return appender.list.stream()
        .map(ILoggingEvent::getFormattedMessage)
        .filter(message -> message.startsWith("{"))
        .toList();
  }

  private static void assertAllowlistedRefundAudit(JsonNode audit) {
    List<String> fields = new ArrayList<>();
    audit.fieldNames().forEachRemaining(fields::add);
    assertThat(fields)
        .containsExactlyInAnyOrder(
            "serviceId",
            "jti",
            "gameId",
            "externalReferenceId",
            "transactionId",
            "transactionType",
            "refundReason",
            "outcome",
            "replaySource",
            "settledWhileSelfExcluded",
            "correlationId",
            "traceId",
            "spanId");
  }

  private void assertNoPiiMetrics(UUID playerId, String externalReferenceId) {
    assertThat(meterRegistry.find("casino.wallet.game_transactions.total").counters())
        .allSatisfy(counter -> {
          assertThat(counter.getId().getTag("operation")).isNotNull();
          assertThat(counter.getId().getTags().toString())
              .doesNotContain(playerId.toString())
              .doesNotContain(externalReferenceId);
        });
    assertThat(meterRegistry.find("casino.wallet.refund_anomaly.total").counters())
        .allSatisfy(counter -> {
          assertThat(counter.getId().getTag("reason")).isNotNull();
          assertThat(counter.getId().getTags().toString())
              .doesNotContain(playerId.toString())
              .doesNotContain(externalReferenceId);
        });
  }

  private void wager(UUID playerId, String externalRef, String key, String amount)
      throws Exception {
    mockMvc
        .perform(
            mutate(
                playerId,
                "wagers",
                key,
                "{\"amount\":"
                    + amount
                    + ",\"gameId\":\""
                    + GAME_ID
                    + "\",\"externalReferenceId\":\""
                    + externalRef
                    + "\"}"))
        .andExpect(status().isOk());
  }

  private MockHttpServletRequestBuilder mutate(
      UUID playerId, String action, String key, String body) {
    return post("/v1/internal/wallets/" + playerId + "/" + action)
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer "
                + InternalSecurityTestTokens.validServiceToken(
                    InternalWalletTestSupport.CLOCK.instant()))
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private void exclude(UUID playerId) {
    Player player = playerRepository.findById(playerId).orElseThrow();
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(player);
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
                "refund-" + id + "@example.com",
                "refund_" + id.toString().substring(0, 8),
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

  private double anomalyCount(String reason) {
    return java.util.Objects.requireNonNull(
            meterRegistry
                .find("casino.wallet.refund_anomaly.total")
                .tag("reason", reason)
                .counter())
        .count();
  }

  private double refundAnomalyCount(String reason) {
    var counter =
        meterRegistry.find("casino.wallet.refund_anomaly.total").tag("reason", reason).counter();
    return counter != null ? counter.count() : 0.0;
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
      } catch (Exception ex) {
        throw ex;
      } finally {
        executor.shutdownNow();
      }
    }
  }
}
