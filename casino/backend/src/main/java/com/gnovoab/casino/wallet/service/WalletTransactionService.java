package com.gnovoab.casino.wallet.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedService;
import com.gnovoab.casino.shared.security.InternalRefundAuditFilter;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.RefundReason;
import com.gnovoab.casino.wallet.domain.TransactionPageResponse;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.persistence.criteria.Predicate;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional wallet write/read paths (ADR-002, ADR-006):
 *
 * <ul>
 *   <li>DEPOSIT/WITHDRAWAL: player-initiated, 24h idempotency replay
 *   <li>WAGER/PAYOUT: game-service-initiated, two-tier idempotency (24h idempotency_records +
 *       permanent ledger dedup), tiered bounds, and bounded self-exclusion settlement window
 *   <li>LOOKUP: read-only reconciliation lookup with zero {@code FOR UPDATE} locks
 * </ul>
 *
 * <p>Global lock order: {@code advisory(identity_hash) -> players (FOR UPDATE) -> wallets (FOR
 * UPDATE) -> child tables (ledger_entries, idempotency_records, self_exclusions, refresh_tokens,
 * compliance_audit_logs)}.
 */
@Service
public class WalletTransactionService {

  private static final Logger LOG = LoggerFactory.getLogger(WalletTransactionService.class);
  private static final Duration IDEMPOTENCY_RETENTION = Duration.ofHours(24);
  private static final Pattern GAME_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");

  private static final String METRIC_TRANSACTIONS = "casino.wallet.game_transactions.total";
  private static final String METRIC_DURATION = "casino.wallet.game_transactions.duration";
  private static final String METRIC_PAYOUT_ANOMALY = "casino.wallet.payout_anomaly.total";
  private static final String METRIC_REFUND_ANOMALY = "casino.wallet.refund_anomaly.total";
  private static final String ANOMALY_WINDOW_EXPIRED = "window_expired";
  private static final String ANOMALY_WAGER_NOT_FOUND = "wager_not_found";
  private static final String ANOMALY_GAME_MISMATCH = "game_mismatch";
  private static final String ANOMALY_SELF_EXCLUDED_SETTLEMENT = "self_excluded_settlement";
  private static final String ANOMALY_HIGH_MULTIPLIER = "high_multiplier";
  private static final String ANOMALY_SELF_EXCLUDED_REFUND = "self_excluded_refund";
  private static final String ANOMALY_REFUND_EXCEEDS_WAGER = "refund_exceeds_wager";
  private static final String ANOMALY_SETTLEMENT_CONFLICT = "settlement_conflict";

  // Boot 4 registers no ObjectMapper bean (JwtService precedent: own instance). JavaTimeModule
  // is required for Instant fields; timestamps stay ISO strings to mirror API wire format.
  private static final ObjectMapper OBJECT_MAPPER =
      JsonMapper.builder()
          .addModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
          .build();

  private final PlayerRepository playerRepository;
  private final WalletRepository walletRepository;
  private final LedgerEntryRepository ledgerEntryRepository;
  private final IdempotencyRecordRepository idempotencyRecordRepository;
  private final SettlementConflictResolver settlementConflictResolver;
  private final WalletProperties walletProperties;
  private final Clock clock;
  private final MeterRegistry meterRegistry;

  public WalletTransactionService(
      PlayerRepository playerRepository,
      WalletRepository walletRepository,
      LedgerEntryRepository ledgerEntryRepository,
      IdempotencyRecordRepository idempotencyRecordRepository,
      SettlementConflictResolver settlementConflictResolver,
      WalletProperties walletProperties,
      Clock clock,
      MeterRegistry meterRegistry) {
    this.playerRepository = playerRepository;
    this.walletRepository = walletRepository;
    this.ledgerEntryRepository = ledgerEntryRepository;
    this.idempotencyRecordRepository = idempotencyRecordRepository;
    this.settlementConflictResolver = settlementConflictResolver;
    this.walletProperties = walletProperties;
    this.clock = clock;
    this.meterRegistry = meterRegistry;
  }

  @Transactional
  public WalletTransactionResponse deposit(
      UUID playerId, String idempotencyKey, BigDecimal amount) {
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(WalletTransactionService::unauthorized);
    if (player.getStatus() != PlayerStatus.ACTIVE) {
      throw selfExcluded();
    }
    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));
    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);
    String requestHash = requestHash(TransactionType.DEPOSIT, normalizedAmount);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        throw idempotencyConflict();
      }
      return deserializeResponse(existing.get().getResponseBody());
    }
    wallet.applyDeposit(normalizedAmount, now);
    walletRepository.save(wallet);
    LedgerEntry entry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.DEPOSIT,
            normalizedAmount,
            wallet.getBalance(),
            idempotencyKey,
            now);
    ledgerEntryRepository.save(entry);
    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    String responseBody = serializeResponse(response);
    saveOrRenewIdempotency(
        existing, wallet.getId(), idempotencyKey, requestHash, responseBody, now);
    return response;
  }

  /**
   * Simulated player withdrawal (WITHDRAWAL). Locks {@code players} then {@code wallets} in the
   * global ADR-002 order, re-checks ACTIVE status under the player lock (AC-SE-8, AC-WAL-8),
   * replays non-expired idempotency markers within 24h (BR-WAL-3), and debits only when the balance
   * covers the amount (AC-WAL-3, AC-WAL-4).
   */
  @Transactional
  public WalletTransactionResponse withdraw(
      UUID playerId, String idempotencyKey, BigDecimal amount) {
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(WalletTransactionService::unauthorized);
    if (player.getStatus() != PlayerStatus.ACTIVE) {
      throw selfExcluded();
    }
    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));
    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);
    String requestHash = requestHash(TransactionType.WITHDRAWAL, normalizedAmount);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        throw idempotencyConflict();
      }
      return deserializeResponse(existing.get().getResponseBody());
    }
    if (wallet.getBalance().compareTo(normalizedAmount) < 0) {
      throw insufficientFundsForWithdrawal();
    }
    wallet.applyDebit(normalizedAmount, now);
    walletRepository.save(wallet);
    LedgerEntry entry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WITHDRAWAL,
            normalizedAmount,
            wallet.getBalance(),
            idempotencyKey,
            now);
    ledgerEntryRepository.save(entry);
    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    String responseBody = serializeResponse(response);
    saveOrRenewIdempotency(
        existing, wallet.getId(), idempotencyKey, requestHash, responseBody, now);
    return response;
  }

  /**
   * Internal game service wager debit (WAGER). Two-tier idempotency: Tier 1 (idempotency_records,
   * 24h) then Tier 2 (permanent ledger dedup). New wagers fail closed on SELF_EXCLUDED; replay
   * returns original receipt.
   */
  @Transactional
  public WalletTransactionResponse debitGameWager(
      UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    long startedAt = System.nanoTime();
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(() -> {
              finish(
                  "WAGER",
                  "player_not_found",
                  gameId,
                  serviceId,
                  null,
                  null,
                  false,
                  TransactionType.WAGER,
                  externalReferenceId,
                  startedAt);
              return playerNotFound(playerId);
            });

    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));

    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);
    String requestHash =
        requestHash(TransactionType.WAGER, normalizedAmount, gameId, externalReferenceId);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        finish(
            "WAGER",
            "idempotency_conflict",
            gameId,
            serviceId,
            null,
            null,
            false,
            TransactionType.WAGER,
            externalReferenceId,
            startedAt);
        throw idempotencyConflict();
      }
      WalletTransactionResponse replay = deserializeResponse(existing.get().getResponseBody());
      finish(
          "WAGER",
          "replayed_idempotency_record",
          gameId,
          serviceId,
          replay.transactionId().toString(),
          "idempotency_record",
          false,
          TransactionType.WAGER,
          externalReferenceId,
          startedAt);
      return replay;
    }

    Optional<LedgerEntry> existingLedger =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.WAGER);
    if (existingLedger.isPresent()) {
      LedgerEntry entry = existingLedger.get();
      String entryGameId = entry.getGameId();
      if (entryGameId == null
          || entry.getAmount().compareTo(normalizedAmount) != 0
          || !entryGameId.equals(gameId)) {
        finish(
            "WAGER",
            "external_reference_conflict",
            gameId,
            serviceId,
            null,
            null,
            false,
            TransactionType.WAGER,
            externalReferenceId,
            startedAt);
        throw externalReferenceConflict();
      }
      finish(
          "WAGER",
          "replayed_permanent",
          gameId,
          serviceId,
          entry.getId().toString(),
          "permanent_ledger",
          false,
          TransactionType.WAGER,
          externalReferenceId,
          startedAt);
      return WalletTransactionResponse.fromLedgerEntry(entry);
    }

    if (player.getStatus() != PlayerStatus.ACTIVE) {
      finish(
          "WAGER",
          "self_excluded",
          gameId,
          serviceId,
          null,
          null,
          false,
          TransactionType.WAGER,
          externalReferenceId,
          startedAt);
      throw selfExcludedInternal();
    }

    if (wallet.getBalance().compareTo(normalizedAmount) < 0) {
      finish(
          "WAGER",
          "insufficient_funds",
          gameId,
          serviceId,
          null,
          null,
          false,
          TransactionType.WAGER,
          externalReferenceId,
          startedAt);
      throw insufficientFunds();
    }

    wallet.applyDebit(normalizedAmount, now);
    walletRepository.save(wallet);
    LedgerEntry entry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WAGER,
            normalizedAmount,
            wallet.getBalance(),
            idempotencyKey,
            externalReferenceId,
            gameId,
            now);
    ledgerEntryRepository.save(entry);
    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    saveOrRenewIdempotency(
        existing, wallet.getId(), idempotencyKey, requestHash, serializeResponse(response), now);
    finish(
        "WAGER",
        "settled",
        gameId,
        serviceId,
        entry.getId().toString(),
        null,
        false,
        TransactionType.WAGER,
        externalReferenceId,
        startedAt);
    return response;
  }

  /**
   * Internal game service payout credit (PAYOUT). Two-tier idempotency: Tier 1
   * (idempotency_records, 24h) then Tier 2 (permanent ledger dedup). Requires prior settled WAGER
   * matching (wallet_id, external_reference_id, game_id). SELF_EXCLUDED settlement allowed only
   * within the configured settlement window from wager.createdAt.
   */
  @Transactional
  public WalletTransactionResponse creditGamePayout(
      UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    long startedAt = System.nanoTime();
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(() -> {
              finish(
                  "PAYOUT",
                  "player_not_found",
                  gameId,
                  serviceId,
                  null,
                  null,
                  false,
                  TransactionType.PAYOUT,
                  externalReferenceId,
                  startedAt);
              return playerNotFound(playerId);
            });

    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));

    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);
    String requestHash =
        requestHash(TransactionType.PAYOUT, normalizedAmount, gameId, externalReferenceId);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        finish(
            "PAYOUT",
            "idempotency_conflict",
            gameId,
            serviceId,
            null,
            null,
            false,
            TransactionType.PAYOUT,
            externalReferenceId,
            startedAt);
        throw idempotencyConflict();
      }
      WalletTransactionResponse replay = deserializeResponse(existing.get().getResponseBody());
      finish(
          "PAYOUT",
          "replayed_idempotency_record",
          gameId,
          serviceId,
          replay.transactionId().toString(),
          "idempotency_record",
          false,
          TransactionType.PAYOUT,
          externalReferenceId,
          startedAt);
      return replay;
    }

    Optional<LedgerEntry> existingPayout =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.PAYOUT);
    if (existingPayout.isPresent()) {
      LedgerEntry entry = existingPayout.get();
      String entryGameId = entry.getGameId();
      if (entryGameId == null
          || entry.getAmount().compareTo(normalizedAmount) != 0
          || !entryGameId.equals(gameId)) {
        finish(
            "PAYOUT",
            "external_reference_conflict",
            gameId,
            serviceId,
            null,
            null,
            false,
            TransactionType.PAYOUT,
            externalReferenceId,
            startedAt);
        throw externalReferenceConflict();
      }
      finish(
          "PAYOUT",
          "replayed_permanent",
          gameId,
          serviceId,
          entry.getId().toString(),
          "permanent_ledger",
          false,
          TransactionType.PAYOUT,
          externalReferenceId,
          startedAt);
      return WalletTransactionResponse.fromLedgerEntry(entry);
    }

    if (ledgerEntryRepository
        .findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.REFUND)
        .isPresent()) {
      finish(
          "PAYOUT",
          "settlement_conflict",
          gameId,
          serviceId,
          null,
          null,
          false,
          TransactionType.PAYOUT,
          externalReferenceId,
          startedAt);
      throw settlementConflict(
          "External reference was already settled by a refund; payout is not allowed.");
    }

    Optional<LedgerEntry> priorWager =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.WAGER);
    if (priorWager.isEmpty()) {
      incrementPayoutAnomaly(ANOMALY_WAGER_NOT_FOUND, serviceId, gameId);
      finish(
          "PAYOUT",
          "wager_not_found",
          gameId,
          serviceId,
          null,
          null,
          false,
          TransactionType.PAYOUT,
          externalReferenceId,
          startedAt);
      throw wagerNotFound();
    }
    LedgerEntry wagerEntry = priorWager.get();
    String wagerGameId = wagerEntry.getGameId();
    if (wagerGameId == null || !wagerGameId.equals(gameId)) {
      incrementPayoutAnomaly(ANOMALY_GAME_MISMATCH, serviceId, gameId);
      finish(
          "PAYOUT",
          "game_mismatch",
          gameId,
          serviceId,
          null,
          null,
          false,
          TransactionType.PAYOUT,
          externalReferenceId,
          startedAt);
      throw gameMismatch();
    }

    boolean settledWhileSelfExcluded =
        switch (player.getStatus()) {
          case ACTIVE -> false;
          case SELF_EXCLUDED -> {
            Instant deadline =
                wagerEntry
                    .getCreatedAt()
                    .plus(Duration.ofHours(walletProperties.selfExcludedPayoutWindowHours()));
            if (now.isAfter(deadline)) {
              incrementPayoutAnomaly(ANOMALY_WINDOW_EXPIRED, serviceId, gameId);
              finish(
                  "PAYOUT",
                  "payout_window_expired",
                  gameId,
                  serviceId,
                  null,
                  null,
                  false,
                  TransactionType.PAYOUT,
                  externalReferenceId,
                  startedAt);
              throw payoutWindowExpired();
            }
            incrementPayoutAnomaly(ANOMALY_SELF_EXCLUDED_SETTLEMENT, serviceId, gameId);
            yield true;
          }
        };

    if (normalizedAmount.compareTo(
            wagerEntry.getAmount().multiply(walletProperties.highMultiplierThreshold()))
        > 0) {
      incrementPayoutAnomaly(ANOMALY_HIGH_MULTIPLIER, serviceId, gameId);
    }

    wallet.applyCredit(normalizedAmount, now);
    walletRepository.save(wallet);
    LedgerEntry entry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.PAYOUT,
            normalizedAmount,
            wallet.getBalance(),
            idempotencyKey,
            externalReferenceId,
            gameId,
            now);
    try {
      ledgerEntryRepository.saveAndFlush(entry);
    } catch (DataIntegrityViolationException ex) {
      Optional<LedgerEntry> existingSettlement =
          settlementConflictResolver.findSettlement(wallet.getId(), externalReferenceId);
      if (existingSettlement.isEmpty()) {
        throw ex;
      }
      boolean sameType = existingSettlement.get().getType() == TransactionType.PAYOUT;
      finish(
          "PAYOUT",
          sameType ? "external_reference_conflict" : "settlement_conflict",
          gameId,
          serviceId,
          null,
          null,
          false,
          TransactionType.PAYOUT,
          externalReferenceId,
          startedAt);
      if (sameType) {
        throw externalReferenceConflict();
      }
      throw settlementConflict(
          "External reference was already settled by a refund; payout is not allowed.");
    }
    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    saveOrRenewIdempotency(
        existing, wallet.getId(), idempotencyKey, requestHash, serializeResponse(response), now);
    finish(
        "PAYOUT",
        "settled",
        gameId,
        serviceId,
        entry.getId().toString(),
        null,
        settledWhileSelfExcluded,
        TransactionType.PAYOUT,
        externalReferenceId,
        startedAt);
    return response;
  }

  /**
   * Internal game service refund credit (REFUND, ADR-007). Two-tier idempotency, mutual exclusion
   * with PAYOUT, prior-WAGER cap, and bounded SELF_EXCLUDED window.
   */
  @Transactional
  public WalletTransactionResponse refund(
      UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      RefundReason reason,
      String serviceId) {
    long startedAt = System.nanoTime();
    String refundReason = reason.name();
    RefundAudit audit =
        new RefundAudit(gameId, serviceId, refundReason, externalReferenceId, startedAt);
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(() -> {
              finishRefund(audit, "player_not_found", null, null, false);
              return playerNotFound(playerId);
            });
    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));
    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);
    String requestHash =
        requestHash(
            TransactionType.REFUND, normalizedAmount, gameId, externalReferenceId, refundReason);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        finishRefund(audit, "idempotency_conflict", null, null, false);
        throw idempotencyConflict();
      }
      WalletTransactionResponse replay = deserializeResponse(existing.get().getResponseBody());
      finishRefund(
          audit,
          "replayed_idempotency_record",
          replay.transactionId().toString(),
          "idempotency_record",
          false);
      return replay;
    }

    Optional<LedgerEntry> existingRefund =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.REFUND);
    if (existingRefund.isPresent()) {
      LedgerEntry entry = existingRefund.get();
      String entryGameId = entry.getGameId();
      if (entryGameId == null
          || entry.getAmount().compareTo(normalizedAmount) != 0
          || !entryGameId.equals(gameId)
          || !refundReason.equals(entry.getRefundReason())) {
        finishRefund(audit, "external_reference_conflict", null, null, false);
        throw externalReferenceConflict();
      }
      finishRefund(
          audit, "replayed_permanent", entry.getId().toString(), "permanent_ledger", false);
      return WalletTransactionResponse.fromLedgerEntry(entry);
    }

    if (ledgerEntryRepository
        .findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.PAYOUT)
        .isPresent()) {
      throw rejectRefund(
          audit,
          ANOMALY_SETTLEMENT_CONFLICT,
          "settlement_conflict",
          settlementConflict(
              "External reference was already settled by a payout; refund is not allowed."));
    }

    boolean selfExcluded =
        switch (player.getStatus()) {
          case ACTIVE -> false;
          case SELF_EXCLUDED -> true;
        };

    Optional<LedgerEntry> priorWager =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.WAGER);
    if (priorWager.isEmpty()) {
      throw rejectRefund(audit, ANOMALY_WAGER_NOT_FOUND, "wager_not_found", wagerNotFound());
    }
    LedgerEntry wagerEntry = priorWager.get();
    String wagerGameId = wagerEntry.getGameId();
    if (wagerGameId == null || !wagerGameId.equals(gameId)) {
      throw rejectRefund(audit, ANOMALY_GAME_MISMATCH, "game_mismatch", refundGameMismatch());
    }
    if (normalizedAmount.compareTo(wagerEntry.getAmount()) > 0) {
      throw rejectRefund(
          audit, ANOMALY_REFUND_EXCEEDS_WAGER, "refund_exceeds_wager", refundExceedsWager());
    }
    if (selfExcluded) {
      Instant deadline =
          wagerEntry
              .getCreatedAt()
              .plus(Duration.ofHours(walletProperties.selfExcludedPayoutWindowHours()));
      if (now.isAfter(deadline)) {
        throw rejectRefund(
            audit, ANOMALY_WINDOW_EXPIRED, "refund_window_expired", refundWindowExpired());
      }
    }

    wallet.applyCredit(normalizedAmount, now);
    walletRepository.save(wallet);
    LedgerEntry entry =
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.REFUND,
            normalizedAmount,
            wallet.getBalance(),
            idempotencyKey,
            externalReferenceId,
            gameId,
            refundReason,
            now);
    try {
      ledgerEntryRepository.saveAndFlush(entry);
    } catch (DataIntegrityViolationException ex) {
      Optional<LedgerEntry> existingSettlement =
          settlementConflictResolver.findSettlement(wallet.getId(), externalReferenceId);
      if (existingSettlement.isEmpty()) {
        throw ex;
      }
      boolean sameType = existingSettlement.get().getType() == TransactionType.REFUND;
      if (!sameType) {
        incrementRefundAnomaly(ANOMALY_SETTLEMENT_CONFLICT, serviceId, gameId);
      }
      finishRefund(
          audit,
          sameType ? "external_reference_conflict" : "settlement_conflict",
          null,
          null,
          false);
      if (sameType) {
        throw externalReferenceConflict();
      }
      throw settlementConflict(
          "External reference was already settled by a payout; refund is not allowed.");
    }
    if (selfExcluded) {
      incrementRefundAnomaly(ANOMALY_SELF_EXCLUDED_REFUND, serviceId, gameId);
    }
    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    saveOrRenewIdempotency(
        existing, wallet.getId(), idempotencyKey, requestHash, serializeResponse(response), now);
    finishRefund(audit, "settled", entry.getId().toString(), null, selfExcluded);
    return response;
  }

  /**
   * Read-only ledger entry lookup for reconciliation (GET /ledger-entries). Runs under read-only
   * transaction with zero {@code FOR UPDATE} locks and returns leak-free 404 on absence or
   * cross-game mismatch.
   */
  @Transactional(readOnly = true)
  public WalletTransactionResponse getLedgerEntry(
      UUID playerId, String externalReferenceId, TransactionType type, String gameId) {
    long startedAt = System.nanoTime();
    String serviceId = currentCallerService();
    Optional<Wallet> wallet = walletRepository.findByPlayerId(playerId);
    if (wallet.isEmpty()) {
      finish(
          "LOOKUP",
          "player_not_found",
          gameId,
          serviceId,
          null,
          null,
          false,
          type,
          externalReferenceId,
          startedAt);
      throw playerNotFound(playerId);
    }
    Optional<LedgerEntry> entry =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.get().getId(), externalReferenceId, type);
    if (entry.isEmpty()) {
      finish(
          "LOOKUP",
          "ledger_entry_not_found",
          gameId,
          serviceId,
          null,
          null,
          false,
          type,
          externalReferenceId,
          startedAt);
      throw ledgerEntryNotFound();
    }
    LedgerEntry ledgerEntry = entry.get();
    String entryGameId = ledgerEntry.getGameId();
    if (entryGameId == null || !entryGameId.equals(gameId)) {
      finish(
          "LOOKUP",
          "ledger_entry_not_found",
          gameId,
          serviceId,
          null,
          null,
          false,
          type,
          externalReferenceId,
          startedAt);
      throw ledgerEntryNotFound();
    }
    finish(
        "LOOKUP",
        "found",
        gameId,
        serviceId,
        ledgerEntry.getId().toString(),
        null,
        false,
        type,
        externalReferenceId,
        startedAt);
    return WalletTransactionResponse.fromLedgerEntry(ledgerEntry);
  }

  /** Paginated read-only transaction history for the authenticated player's wallet. */
  @Transactional(readOnly = true)
  public TransactionPageResponse getTransactions(
      UUID walletId,
      @Nullable TransactionType type,
      @Nullable Instant from,
      @Nullable Instant to,
      int page,
      int pageSize) {
    Specification<LedgerEntry> specification =
        (root, query, cb) -> {
          List<Predicate> predicates = new ArrayList<>();
          predicates.add(cb.equal(root.get("walletId"), walletId));
          if (type != null) {
            predicates.add(cb.equal(root.get("type"), type));
          }
          if (from != null) {
            predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
          }
          if (to != null) {
            predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
          }
          return cb.and(predicates.toArray(Predicate[]::new));
        };
    Page<LedgerEntry> result =
        ledgerEntryRepository.findAll(
            specification,
            PageRequest.of(page, pageSize, Sort.by(Sort.Direction.DESC, "createdAt", "id")));
    return TransactionPageResponse.of(
        result.getContent(),
        result.getNumber(),
        result.getSize(),
        result.getTotalElements(),
        result.getTotalPages());
  }

  static String requestHash(TransactionType type, BigDecimal amount) {
    String payload =
        type.name() + "|" + amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    return sha256Hex(payload);
  }

  /** Request hash for WAGER/PAYOUT includes gameId and externalReferenceId for permanent dedup. */
  static String requestHash(
      TransactionType type, BigDecimal amount, String gameId, String externalReferenceId) {
    String payload =
        type.name()
            + "|"
            + amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString()
            + "|"
            + gameId
            + "|"
            + externalReferenceId;
    return sha256Hex(payload);
  }

  /** Request hash for REFUND includes gameId, externalReferenceId, and internal reason. */
  static String requestHash(
      TransactionType type,
      BigDecimal amount,
      String gameId,
      String externalReferenceId,
      String refundReason) {
    String payload =
        type.name()
            + "|"
            + amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString()
            + "|"
            + gameId
            + "|"
            + externalReferenceId
            + "|"
            + refundReason;
    return sha256Hex(payload);
  }

  private static String sha256Hex(String payload) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm not available", ex);
    }
  }

  private void saveOrRenewIdempotency(
      Optional<IdempotencyRecord> existing,
      UUID walletId,
      String idempotencyKey,
      String requestHash,
      String responseBody,
      Instant now) {
    if (existing.isPresent()) {
      IdempotencyRecord record = existing.get();
      record.renew(requestHash, responseBody, now, now.plus(IDEMPOTENCY_RETENTION));
      idempotencyRecordRepository.save(record);
    } else {
      idempotencyRecordRepository.save(
          new IdempotencyRecord(
              walletId,
              idempotencyKey,
              requestHash,
              HttpStatus.OK.value(),
              responseBody,
              now,
              now.plus(IDEMPOTENCY_RETENTION)));
    }
  }

  private String serializeResponse(WalletTransactionResponse response) {
    try {
      return OBJECT_MAPPER.writeValueAsString(response);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Failed to serialize wallet transaction response", ex);
    }
  }

  private WalletTransactionResponse deserializeResponse(String responseBody) {
    try {
      return OBJECT_MAPPER.readValue(responseBody, WalletTransactionResponse.class);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Stored wallet transaction response is unreadable", ex);
    }
  }

  private void finish(
      String operation,
      String outcome,
      @Nullable String gameId,
      @Nullable String serviceId,
      @Nullable String transactionId,
      @Nullable String replaySource,
      boolean settledWhileSelfExcluded,
      TransactionType transactionType,
      String externalReferenceId,
      long startedAt) {
    finishInternal(
        operation,
        outcome,
        gameId,
        serviceId,
        transactionId,
        replaySource,
        settledWhileSelfExcluded,
        transactionType,
        externalReferenceId,
        startedAt,
        null);
  }

  private void finishRefund(
      RefundAudit audit,
      String outcome,
      @Nullable String transactionId,
      @Nullable String replaySource,
      boolean settledWhileSelfExcluded) {
    finishInternal(
        "REFUND",
        outcome,
        audit.gameId(),
        audit.serviceId(),
        transactionId,
        replaySource,
        settledWhileSelfExcluded,
        TransactionType.REFUND,
        audit.externalReferenceId(),
        audit.startedAt(),
        audit.reason());
  }

  private CasinoException rejectRefund(
      RefundAudit audit, String anomalyReason, String outcome, CasinoException ex) {
    incrementRefundAnomaly(anomalyReason, audit.serviceId(), audit.gameId());
    finishRefund(audit, outcome, null, null, false);
    return ex;
  }

  private void finishInternal(
      String operation,
      String outcome,
      @Nullable String gameId,
      @Nullable String serviceId,
      @Nullable String transactionId,
      @Nullable String replaySource,
      boolean settledWhileSelfExcluded,
      TransactionType transactionType,
      String externalReferenceId,
      long startedAt,
      @Nullable String refundReason) {
    String boundedGameId =
        gameId != null && GAME_ID_PATTERN.matcher(gameId).matches() ? gameId : "invalid";
    String boundedService =
        serviceId != null && !serviceId.isBlank() ? serviceId : "unauthenticated";
    long durationNanos = Math.max(0L, System.nanoTime() - startedAt);
    Counter.builder(METRIC_TRANSACTIONS)
        .tags(
            "operation", operation,
            "outcome", outcome,
            "game_id", boundedGameId,
            "caller_service", boundedService)
        .register(meterRegistry)
        .increment();
    Timer.builder(METRIC_DURATION)
        .tags(
            "operation", operation,
            "outcome", outcome,
            "game_id", boundedGameId,
            "caller_service", boundedService)
        .register(meterRegistry)
        .record(Duration.ofNanos(durationNanos));

    Map<String, @Nullable Object> audit = new LinkedHashMap<>();
    audit.put("serviceId", boundedService);
    audit.put("jti", currentJti());
    audit.put("gameId", boundedGameId);
    audit.put("externalReferenceId", externalReferenceId);
    audit.put("transactionId", transactionId);
    audit.put("transactionType", transactionType.name());
    if (refundReason != null) {
      audit.put("refundReason", refundReason);
    }
    audit.put("outcome", outcome);
    audit.put("replaySource", replaySource);
    audit.put("settledWhileSelfExcluded", settledWhileSelfExcluded);
    audit.put("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY));
    audit.put("traceId", MDC.get("traceId"));
    audit.put("spanId", MDC.get("spanId"));
    try {
      LOG.info("{}", OBJECT_MAPPER.writeValueAsString(audit));
      if (transactionType == TransactionType.REFUND) {
        InternalRefundAuditFilter.markAuditEmittedForCurrentRequest();
      }
    } catch (JsonProcessingException ex) {
      LOG.warn("Wallet audit record serialization failed");
    }
  }

  private void incrementPayoutAnomaly(String reason, String serviceId, String gameId) {
    incrementAnomaly(METRIC_PAYOUT_ANOMALY, reason, serviceId, gameId);
  }

  private void incrementRefundAnomaly(String reason, String serviceId, String gameId) {
    incrementAnomaly(METRIC_REFUND_ANOMALY, reason, serviceId, gameId);
  }

  private void incrementAnomaly(
      String metric, String reason, @Nullable String serviceId, @Nullable String gameId) {
    Counter.builder(metric)
        .tags(
            "reason", reason,
            "caller_service",
                serviceId != null && !serviceId.isBlank() ? serviceId : "unauthenticated",
            "game_id",
                gameId != null && GAME_ID_PATTERN.matcher(gameId).matches() ? gameId : "invalid")
        .register(meterRegistry)
        .increment();
  }

  private static @Nullable String currentJti() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null
        && authentication.getPrincipal() instanceof AuthenticatedService service) {
      return service.jti();
    }
    return null;
  }

  private static String currentCallerService() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null
        && authentication.getPrincipal() instanceof AuthenticatedService service) {
      return service.serviceId();
    }
    return "unauthenticated";
  }

  private static IllegalStateException invariantViolation(UUID playerId) {
    LOG.error("Wallet invariant violated: ACTIVE player has no wallet row: playerId={}", playerId);
    return new IllegalStateException("Wallet invariant violated: ACTIVE player has no wallet row");
  }

  private static CasinoException unauthorized() {
    return new CasinoException(
        HttpStatus.UNAUTHORIZED,
        "UNAUTHORIZED",
        "Unauthorized",
        "Missing, invalid, or expired authentication credentials.");
  }

  private static CasinoException selfExcluded() {
    return new CasinoException(
        HttpStatus.FORBIDDEN,
        "SELF_EXCLUDED",
        "Self-Excluded",
        "Account is blocked due to active self-exclusion.",
        null,
        true);
  }

  private static CasinoException selfExcludedInternal() {
    return new CasinoException(
        HttpStatus.FORBIDDEN,
        "SELF_EXCLUDED",
        "Self-Excluded",
        "Player is self-excluded and cannot place new wagers.");
  }

  private static CasinoException idempotencyConflict() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "IDEMPOTENCY_KEY_CONFLICT",
        "Idempotency Key Conflict",
        "Idempotency-Key was already used with a different payload.");
  }

  private static CasinoException externalReferenceConflict() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "EXTERNAL_REFERENCE_CONFLICT",
        "External Reference Conflict",
        "External reference was already settled with a different amount or gameId.");
  }

  private static CasinoException insufficientFunds() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "INSUFFICIENT_FUNDS",
        "Insufficient Funds",
        "Requested wager exceeds available play-money balance.");
  }

  private static CasinoException insufficientFundsForWithdrawal() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "INSUFFICIENT_FUNDS",
        "Insufficient Funds",
        "Requested withdrawal exceeds available play-money balance.");
  }

  private static CasinoException wagerNotFound() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "WAGER_NOT_FOUND",
        "Wager Not Found",
        "No prior settled wager exists for the given externalReferenceId.");
  }

  private static CasinoException gameMismatch() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "GAME_MISMATCH",
        "Game Mismatch",
        "Payout gameId does not match the prior wager's gameId.");
  }

  private static CasinoException payoutWindowExpired() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "PAYOUT_WINDOW_EXPIRED",
        "Payout Window Expired",
        "Payout settlement window for this self-excluded player's prior wager has expired.");
  }

  private static CasinoException refundGameMismatch() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "GAME_MISMATCH",
        "Game Mismatch",
        "Refund gameId does not match the prior settled wager for this externalReferenceId.");
  }

  private static CasinoException refundExceedsWager() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "REFUND_EXCEEDS_WAGER",
        "Refund Exceeds Wager",
        "Refund amount exceeds the prior settled wager amount.");
  }

  private static CasinoException refundWindowExpired() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "REFUND_WINDOW_EXPIRED",
        "Refund Window Expired",
        "Refund settlement window for this self-excluded player's prior wager has expired.");
  }

  private static CasinoException settlementConflict(String detail) {
    return new CasinoException(
        HttpStatus.CONFLICT, "SETTLEMENT_CONFLICT", "Settlement Conflict", detail);
  }

  private record RefundAudit(
      String gameId, String serviceId, String reason, String externalReferenceId, long startedAt) {}

  private static CasinoException playerNotFound(UUID playerId) {
    LOG.debug("Player not found for internal wallet operation: playerId={}", playerId);
    return new CasinoException(
        HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player Not Found", "Player was not found.");
  }

  private static CasinoException ledgerEntryNotFound() {
    return new CasinoException(
        HttpStatus.NOT_FOUND,
        "LEDGER_ENTRY_NOT_FOUND",
        "Ledger Entry Not Found",
        "No settled ledger entry was found for the requested reference, type, and gameId.");
  }
}
