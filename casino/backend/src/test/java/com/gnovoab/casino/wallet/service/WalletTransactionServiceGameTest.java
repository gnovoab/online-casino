package com.gnovoab.casino.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedService;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionPageResponse;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("WalletTransactionService WAGER/PAYOUT/Lookup Unit Tests (AC-WG-1..16, TM-H4, TM-M3)")
class WalletTransactionServiceGameTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
  private static final String KEY = "wager:round-001";
  private static final String EXT_REF = "round-001";
  private static final String GAME_ID = "classic-3reel";
  private static final String SERVICE_ID = "slot-engine";
  private static final ObjectMapper MAPPER =
      JsonMapper.builder()
          .addModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
          .build();

  private PlayerRepository playerRepository;
  private WalletRepository walletRepository;
  private LedgerEntryRepository ledgerEntryRepository;
  private IdempotencyRecordRepository idempotencyRecordRepository;
  private SimpleMeterRegistry meterRegistry;
  private WalletTransactionService service;
  private UUID playerId;
  private Wallet wallet;

  @BeforeEach
  void setUp() {
    playerRepository = mock(PlayerRepository.class);
    walletRepository = mock(WalletRepository.class);
    ledgerEntryRepository = mock(LedgerEntryRepository.class);
    idempotencyRecordRepository = mock(IdempotencyRecordRepository.class);
    meterRegistry = new SimpleMeterRegistry();
    service =
        new WalletTransactionService(
            playerRepository,
            walletRepository,
            ledgerEntryRepository,
            idempotencyRecordRepository,
            new WalletProperties(
                new BigDecimal("10000.00"),
                new BigDecimal("1000000.00"),
                48L,
                new BigDecimal("1000")),
            Clock.fixed(NOW, ZoneOffset.UTC),
            meterRegistry);
    playerId = UUID.randomUUID();
    wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    setServicePrincipal();
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName(
      "WAGER debits wallet, appends ledger + idempotency record, and records bounded metrics")
  void wagerSettledHappyPath() {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(any(), any(), any()))
        .thenReturn(Optional.empty());

    WalletTransactionResponse response =
        service.debitGameWager(playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID);

    assertThat(response.type()).isEqualTo(TransactionType.WAGER);
    assertThat(response.amount()).isEqualByComparingTo("2.50");
    assertThat(response.balanceAfter()).isEqualByComparingTo("97.50");
    assertThat(response.gameId()).isEqualTo(GAME_ID);
    assertThat(response.externalReferenceId()).isEqualTo(EXT_REF);
    assertThat(wallet.getBalance()).isEqualByComparingTo("97.50");

    ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
    verify(ledgerEntryRepository).save(ledgerCaptor.capture());
    assertThat(ledgerCaptor.getValue().getType()).isEqualTo(TransactionType.WAGER);
    assertThat(ledgerCaptor.getValue().getGameId()).isEqualTo(GAME_ID);
    ArgumentCaptor<IdempotencyRecord> recordCaptor =
        ArgumentCaptor.forClass(IdempotencyRecord.class);
    verify(idempotencyRecordRepository).save(recordCaptor.capture());
    assertThat(recordCaptor.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    assertThat(recordCaptor.getValue().getRequestHash())
        .isEqualTo(
            WalletTransactionService.requestHash(
                TransactionType.WAGER, new BigDecimal("2.50"), GAME_ID, EXT_REF));

    assertThat(
            meterRegistry
                .get("casino.wallet.game_transactions.total")
                .tags(
                    "operation",
                    "WAGER",
                    "outcome",
                    "settled",
                    "game_id",
                    GAME_ID,
                    "caller_service",
                    SERVICE_ID)
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(meterRegistry.get("casino.wallet.game_transactions.duration").timer()).isNotNull();
  }

  @Test
  @DisplayName("WAGER Tier 1 replay returns stored response with zero mutation")
  void wagerTier1Replay() throws Exception {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            GAME_ID,
            EXT_REF,
            NOW.minusSeconds(5));
    IdempotencyRecord record =
        record(
            WalletTransactionService.requestHash(
                TransactionType.WAGER, new BigDecimal("2.50"), GAME_ID, EXT_REF),
            stored,
            NOW.plusSeconds(3600));
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(record));

    WalletTransactionResponse actual =
        service.debitGameWager(playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID);

    assertThat(actual).isEqualTo(stored);
    assertThat(wallet.getBalance()).isEqualByComparingTo("100.00");
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
    assertThat(
            meterRegistry
                .get("casino.wallet.game_transactions.total")
                .tags("outcome", "replayed_idempotency_record")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("WAGER Tier 1 conflict returns 409 IDEMPOTENCY_KEY_CONFLICT")
  void wagerTier1Conflict() throws Exception {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            GAME_ID,
            EXT_REF,
            NOW.minusSeconds(5));
    IdempotencyRecord record = record("different-hash", stored, NOW.plusSeconds(3600));
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(record));

    assertThatThrownBy(() ->
            service.debitGameWager(
                playerId, KEY, new BigDecimal("3.00"), EXT_REF, GAME_ID, SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
        });
    verify(ledgerEntryRepository, never()).save(any());
  }

  @Test
  @DisplayName("WAGER Tier 2 permanent replay returns original ledger receipt with zero writes")
  void wagerTier2Replay() {
    stubLocked(PlayerStatus.SELF_EXCLUDED, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    LedgerEntry existing =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            KEY,
            EXT_REF,
            GAME_ID,
            NOW.minus(Duration.ofHours(30)));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(existing));

    WalletTransactionResponse actual =
        service.debitGameWager(playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID);

    assertThat(actual.transactionId()).isEqualTo(existing.getId());
    assertThat(actual.balanceAfter()).isEqualByComparingTo("97.50");
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
    verify(walletRepository, never()).save(any());
    assertThat(
            meterRegistry
                .get("casino.wallet.game_transactions.total")
                .tags("outcome", "replayed_permanent")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("WAGER Tier 2 conflict on amount or gameId returns 409 EXTERNAL_REFERENCE_CONFLICT")
  void wagerTier2Conflict() {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    LedgerEntry existing =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("5.00"),
            new BigDecimal("95.00"),
            KEY,
            EXT_REF,
            GAME_ID,
            NOW.minus(Duration.ofHours(30)));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(existing));

    assertThatThrownBy(() ->
            service.debitGameWager(
                playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("EXTERNAL_REFERENCE_CONFLICT");
        });
  }

  @Test
  @DisplayName("WAGER rejects missing player 404, SELF_EXCLUDED 403, and insufficient 422")
  void wagerFailureBranches() {
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.empty());
    assertThatThrownBy(() ->
            service.debitGameWager(
                playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
          assertThat(ce.getErrorCode()).isEqualTo("PLAYER_NOT_FOUND");
        });

    Player excluded = player(PlayerStatus.SELF_EXCLUDED);
    stubLocked(excluded, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(any(), any(), any()))
        .thenReturn(Optional.empty());
    assertThatThrownBy(() ->
            service.debitGameWager(
                playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    Wallet lowBalance =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("1.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(PlayerStatus.ACTIVE, lowBalance);
    assertThatThrownBy(() ->
            service.debitGameWager(
                playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
          assertThat(ce.getErrorCode()).isEqualTo("INSUFFICIENT_FUNDS");
        });
  }

  @Test
  @DisplayName("Expired idempotency marker reused for a new externalReferenceId renews in place")
  void expiredMarkerRenewedForNewWager() throws Exception {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(any(), any(), any()))
        .thenReturn(Optional.empty());
    WalletTransactionResponse old =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            GAME_ID,
            "old-round",
            NOW.minus(Duration.ofDays(2)));
    IdempotencyRecord expired =
        new IdempotencyRecord(
            wallet.getId(),
            KEY,
            "old-hash",
            200,
            MAPPER.writeValueAsString(old),
            NOW.minus(Duration.ofDays(2)),
            NOW);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(expired));

    WalletTransactionResponse response =
        service.debitGameWager(playerId, KEY, new BigDecimal("2.50"), EXT_REF, GAME_ID, SERVICE_ID);

    assertThat(response.transactionId()).isNotEqualTo(old.transactionId());
    assertThat(expired.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    verify(idempotencyRecordRepository).save(expired);
    verify(ledgerEntryRepository).save(any());
  }

  @Test
  @DisplayName("PAYOUT active success credits wallet and records audit allowlist + metrics")
  void payoutSettledActive() throws Exception {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    LedgerEntry wagerEntry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "wager:round-001",
            EXT_REF,
            GAME_ID,
            NOW.minus(Duration.ofMinutes(5)));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.PAYOUT))
        .thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(wagerEntry));

    Logger logger = (Logger) LoggerFactory.getLogger(WalletTransactionService.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(logger.getLoggerContext());
    appender.start();
    logger.addAppender(appender);
    WalletTransactionResponse response;
    try {
      response =
          service.creditGamePayout(
              playerId, "payout:round-001", new BigDecimal("12.50"), EXT_REF, GAME_ID, SERVICE_ID);
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }

    assertThat(response.type()).isEqualTo(TransactionType.PAYOUT);
    assertThat(response.balanceAfter()).isEqualByComparingTo("112.50");
    assertThat(wallet.getBalance()).isEqualByComparingTo("112.50");
    verify(ledgerEntryRepository).save(any(LedgerEntry.class));

    List<JsonNode> auditEvents = new ArrayList<>();
    for (ILoggingEvent event : appender.list) {
      String message = event.getFormattedMessage();
      if (message.startsWith("{")) {
        auditEvents.add(MAPPER.readTree(message));
      }
    }
    assertThat(auditEvents).hasSize(1);
    JsonNode audit = auditEvents.getFirst();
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
            "outcome",
            "replaySource",
            "settledWhileSelfExcluded",
            "correlationId",
            "traceId",
            "spanId");
    assertThat(audit.get("serviceId").asText()).isEqualTo(SERVICE_ID);
    assertThat(audit.get("gameId").asText()).isEqualTo(GAME_ID);
    assertThat(audit.get("outcome").asText()).isEqualTo("settled");
    assertThat(audit.has("playerId")).isFalse();
    assertThat(audit.toString()).doesNotContain("Bearer");
  }

  @Test
  @DisplayName("PAYOUT Tier 1/Tier 2 replay, conflicts, and expired marker branches")
  void payoutReplayConflictBranches() throws Exception {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.PAYOUT,
            new BigDecimal("12.50"),
            new BigDecimal("112.50"),
            GAME_ID,
            EXT_REF,
            NOW.minusSeconds(5));
    IdempotencyRecord matching =
        record(
            WalletTransactionService.requestHash(
                TransactionType.PAYOUT, new BigDecimal("12.50"), GAME_ID, EXT_REF),
            stored,
            NOW.plusSeconds(3600));
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(matching));
    assertThat(
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("12.50"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .isEqualTo(stored);

    IdempotencyRecord conflicting = record("other", stored, NOW.plusSeconds(3600));
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(conflicting));
    assertThatThrownBy(() ->
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("13.00"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex ->
            assertThat(((CasinoException) ex).getErrorCode())
                .isEqualTo("IDEMPOTENCY_KEY_CONFLICT"));

    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    LedgerEntry existingPayout =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.PAYOUT,
            new BigDecimal("12.50"),
            new BigDecimal("112.50"),
            "payout:round-001",
            EXT_REF,
            GAME_ID,
            NOW.minus(Duration.ofHours(30)));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.PAYOUT))
        .thenReturn(Optional.of(existingPayout));
    assertThat(
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("12.50"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .extracting(WalletTransactionResponse::transactionId)
        .isEqualTo(existingPayout.getId());

    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.PAYOUT))
        .thenReturn(Optional.of(existingPayout));
    assertThatThrownBy(() ->
            service.creditGamePayout(
                playerId,
                "payout:new-key-1",
                new BigDecimal("13.00"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex ->
            assertThat(((CasinoException) ex).getErrorCode())
                .isEqualTo("EXTERNAL_REFERENCE_CONFLICT"));
  }

  @Test
  @DisplayName("PAYOUT missing player 404, unbacked 422, game mismatch 409 with anomaly metrics")
  void payoutFailureBranches() {
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.empty());
    assertThatThrownBy(() ->
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("12.50"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("PLAYER_NOT_FOUND"));

    stubLocked(PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.PAYOUT))
        .thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.empty());
    assertThatThrownBy(() ->
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("12.50"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
          assertThat(ce.getErrorCode()).isEqualTo("WAGER_NOT_FOUND");
        });
    assertThat(
            meterRegistry
                .get("casino.wallet.payout_anomaly.total")
                .tags(
                    "reason", "wager_not_found",
                    "caller_service", SERVICE_ID,
                    "game_id", GAME_ID)
                .counter()
                .count())
        .isEqualTo(1.0);

    LedgerEntry mismatchedWager =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "wager:round-001",
            EXT_REF,
            "other-game",
            NOW.minusSeconds(60));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(mismatchedWager));
    assertThatThrownBy(() ->
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("12.50"),
                EXT_REF,
                GAME_ID,
                SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_MISMATCH");
        });
    assertThat(
            meterRegistry
                .get("casino.wallet.payout_anomaly.total")
                .tags("reason", "game_mismatch")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("PAYOUT self-excluded exact 48h boundary succeeds; 1ns past rejects 422")
  void payoutSelfExcludedWindowBoundary() {
    Player excluded = player(PlayerStatus.SELF_EXCLUDED);
    stubLocked(excluded, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.PAYOUT))
        .thenReturn(Optional.empty());
    LedgerEntry wagerEntry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("5.00"),
            new BigDecimal("95.00"),
            "wager:round-001",
            EXT_REF,
            GAME_ID,
            NOW.minus(Duration.ofHours(48)));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(wagerEntry));

    WalletTransactionResponse response =
        service.creditGamePayout(
            playerId, "payout:round-001", new BigDecimal("25.00"), EXT_REF, GAME_ID, SERVICE_ID);

    assertThat(response.balanceAfter()).isEqualByComparingTo("125.00");
    assertThat(
            meterRegistry
                .get("casino.wallet.payout_anomaly.total")
                .tags("reason", "self_excluded_settlement")
                .counter()
                .count())
        .isEqualTo(1.0);

    // 1ns past the 48h deadline must reject.
    Player excluded2 = player(PlayerStatus.SELF_EXCLUDED);
    Wallet wallet2 =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(excluded2, wallet2);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet2.getId(), "round-expired", TransactionType.PAYOUT))
        .thenReturn(Optional.empty());
    LedgerEntry expiredWager =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet2.getId(),
            TransactionType.WAGER,
            new BigDecimal("5.00"),
            new BigDecimal("95.00"),
            "wager:round-expired",
            "round-expired",
            GAME_ID,
            NOW.minus(Duration.ofHours(48)).minusNanos(1));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet2.getId(), "round-expired", TransactionType.WAGER))
        .thenReturn(Optional.of(expiredWager));

    assertThatThrownBy(() ->
            service.creditGamePayout(
                playerId,
                "payout:round-expired",
                new BigDecimal("25.00"),
                "round-expired",
                GAME_ID,
                SERVICE_ID))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
          assertThat(ce.getErrorCode()).isEqualTo("PAYOUT_WINDOW_EXPIRED");
        });
    assertThat(
            meterRegistry
                .get("casino.wallet.payout_anomaly.total")
                .tags("reason", "window_expired")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("High-multiplier payout >1000x succeeds and increments anomaly metric")
  void highMultiplierPayout() {
    stubLocked(PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.PAYOUT))
        .thenReturn(Optional.empty());
    LedgerEntry wagerEntry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("1.00"),
            new BigDecimal("99.00"),
            "wager:round-001",
            EXT_REF,
            GAME_ID,
            NOW.minusSeconds(60));
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(wagerEntry));

    WalletTransactionResponse response =
        service.creditGamePayout(
            playerId, "payout:round-001", new BigDecimal("1000.01"), EXT_REF, GAME_ID, SERVICE_ID);

    assertThat(response.type()).isEqualTo(TransactionType.PAYOUT);
    assertThat(
            meterRegistry
                .get("casino.wallet.payout_anomaly.total")
                .tags("reason", "high_multiplier")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName(
      "Read-only lookup returns hit without locks or writes; absent/mismatch 404 identical")
  void lookupBranches() {
    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.of(wallet));
    LedgerEntry entry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            KEY,
            EXT_REF,
            GAME_ID,
            NOW);
    when(ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), EXT_REF, TransactionType.WAGER))
        .thenReturn(Optional.of(entry));

    WalletTransactionResponse response =
        service.getLedgerEntry(playerId, EXT_REF, TransactionType.WAGER, GAME_ID);
    assertThat(response.transactionId()).isEqualTo(entry.getId());
    verify(playerRepository, never()).findByIdForUpdate(any());
    verify(walletRepository, never()).findByPlayerIdForUpdate(any());
    verify(ledgerEntryRepository, never()).save(any());
    verify(walletRepository, never()).save(any());

    CasinoException absent =
        catchCasino(
            () -> service.getLedgerEntry(playerId, EXT_REF, TransactionType.PAYOUT, GAME_ID));
    CasinoException mismatch =
        catchCasino(
            () -> service.getLedgerEntry(playerId, EXT_REF, TransactionType.WAGER, "other-game"));
    assertThat(absent.getErrorCode()).isEqualTo("LEDGER_ENTRY_NOT_FOUND");
    assertThat(mismatch.getErrorCode()).isEqualTo("LEDGER_ENTRY_NOT_FOUND");
    assertThat(absent.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(mismatch.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(absent.getTitle()).isEqualTo(mismatch.getTitle());
    assertThat(absent.getMessage()).isEqualTo(mismatch.getMessage());

    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.empty());
    CasinoException missingPlayer =
        catchCasino(
            () -> service.getLedgerEntry(playerId, EXT_REF, TransactionType.WAGER, GAME_ID));
    assertThat(missingPlayer.getErrorCode()).isEqualTo("PLAYER_NOT_FOUND");
  }

  @Test
  @DisplayName("History query maps page metadata newest-first")
  void historyQueryMapsPage() {
    LedgerEntry first =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            KEY,
            EXT_REF,
            GAME_ID,
            NOW);
    when(ledgerEntryRepository.findAll(any(Specification.class), any(Pageable.class)))
        .thenReturn(new PageImpl<>(List.of(first), PageRequest.of(0, 20), 1));

    TransactionPageResponse page =
        service.getTransactions(
            wallet.getId(), TransactionType.WAGER, NOW.minusSeconds(60), NOW, 0, 20);

    assertThat(page.items()).hasSize(1);
    assertThat(page.items().getFirst().transactionId()).isEqualTo(first.getId());
    assertThat(page.page()).isZero();
    assertThat(page.pageSize()).isEqualTo(20);
    assertThat(page.totalItems()).isEqualTo(1);
    assertThat(page.totalPages()).isEqualTo(1);
  }

  @Test
  @DisplayName("Request hash canonical format includes type, scale-2 amount, gameId, extRef")
  void requestHashFormats() {
    assertThat(WalletTransactionService.requestHash(TransactionType.DEPOSIT, new BigDecimal("2.5")))
        .isEqualTo(
            WalletTransactionService.requestHash(TransactionType.DEPOSIT, new BigDecimal("2.50")));
    assertThat(
            WalletTransactionService.requestHash(
                TransactionType.WAGER, new BigDecimal("2.50"), GAME_ID, EXT_REF))
        .isNotEqualTo(
            WalletTransactionService.requestHash(
                TransactionType.WAGER, new BigDecimal("2.50"), GAME_ID, "round-002"));
  }

  private void stubLocked(PlayerStatus status, Wallet targetWallet) {
    stubLocked(player(status), targetWallet);
  }

  private void stubLocked(Player player, Wallet targetWallet) {
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.of(player));
    when(walletRepository.findByPlayerIdForUpdate(playerId)).thenReturn(Optional.of(targetWallet));
  }

  private IdempotencyRecord record(String hash, WalletTransactionResponse response, Instant expires)
      throws Exception {
    return new IdempotencyRecord(
        wallet.getId(),
        KEY,
        hash,
        200,
        MAPPER.writeValueAsString(response),
        NOW.minusSeconds(60),
        expires);
  }

  private Player player(PlayerStatus status) {
    return new Player(
        playerId,
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        "game@example.com",
        "game_user",
        "$2a$10$hash",
        status,
        NOW.minusSeconds(3600));
  }

  private static CasinoException catchCasino(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
    try {
      c.call();
    } catch (CasinoException ex) {
      return ex;
    } catch (Throwable t) {
      throw new AssertionError("Expected CasinoException but got " + t, t);
    }
    throw new AssertionError("Expected CasinoException but nothing was thrown");
  }

  private static void setServicePrincipal() {
    AuthenticatedService principal =
        new AuthenticatedService(
            SERVICE_ID,
            UUID.randomUUID().toString(),
            Set.of(GAME_ID),
            new BigDecimal("1000.00"),
            new BigDecimal("250000.00"));
    SecurityContextHolder.getContext()
        .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
  }
}
