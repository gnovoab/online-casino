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
import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional wallet write paths (ADR-002, ADR-006): - DEPOSIT/WITHDRAWAL: player-initiated, 24h
 * idempotency replay - WAGER/PAYOUT: game-service-initiated, two-tier idempotency (24h + permanent
 * ledger dedup)
 *
 * <p>All mutations lock {@code players} then {@code wallets} ({@code SELECT ... FOR UPDATE}),
 * re-verifying {@code ACTIVE} under the player lock before balance changes. Lock-timeout rollback
 * (board #41) leaves no tombstone.
 */
@Service
public class WalletTransactionService {

  private static final Logger LOG = LoggerFactory.getLogger(WalletTransactionService.class);
  private static final Duration IDEMPOTENCY_RETENTION = Duration.ofHours(24);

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
  private final Clock clock;

  public WalletTransactionService(
      PlayerRepository playerRepository,
      WalletRepository walletRepository,
      LedgerEntryRepository ledgerEntryRepository,
      IdempotencyRecordRepository idempotencyRecordRepository,
      Clock clock) {
    this.playerRepository = playerRepository;
    this.walletRepository = walletRepository;
    this.ledgerEntryRepository = ledgerEntryRepository;
    this.idempotencyRecordRepository = idempotencyRecordRepository;
    this.clock = clock;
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
    if (existing.isPresent()) {
      // Expired marker (retention elapsed, specs §5): treat as a brand-new deposit by renewing
      // the managed row in place (same PK, no delete+reinsert in one persistence context).
      existing.get().renew(requestHash, responseBody, now, now.plus(IDEMPOTENCY_RETENTION));
      idempotencyRecordRepository.save(existing.get());
    } else {
      idempotencyRecordRepository.save(
          new IdempotencyRecord(
              wallet.getId(),
              idempotencyKey,
              requestHash,
              HttpStatus.OK.value(),
              responseBody,
              now,
              now.plus(IDEMPOTENCY_RETENTION)));
    }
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
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(WalletTransactionService::unauthorized);

    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));

    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);

    // Tier 1: Check non-expired idempotency_records
    String requestHash =
        requestHash(TransactionType.WAGER, normalizedAmount, gameId, externalReferenceId);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        throw idempotencyConflict();
      }
      return deserializeResponse(existing.get().getResponseBody());
    }

    // Tier 2: Check permanent ledger dedup (immune to 24h purge)
    Optional<LedgerEntry> existingLedger =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.WAGER);
    if (existingLedger.isPresent()) {
      LedgerEntry entry = existingLedger.get();
      String entryGameId = entry.getGameId();
      if (entryGameId == null
          || entry.getAmount().compareTo(normalizedAmount) != 0
          || !entryGameId.equals(gameId)) {
        throw externalReferenceConflict();
      }
      // Exact match: reconstruct and return original receipt (zero DB writes)
      LOG.info(
          "WAGER Tier 2 replay: walletId={}, externalReferenceId={}, serviceId={}",
          wallet.getId(),
          externalReferenceId,
          serviceId);
      return WalletTransactionResponse.fromLedgerEntry(entry);
    }

    // New WAGER: enforce ACTIVE status (fail-closed on SELF_EXCLUDED)
    if (player.getStatus() != PlayerStatus.ACTIVE) {
      throw selfExcluded();
    }

    // Check sufficient funds
    if (wallet.getBalance().compareTo(normalizedAmount) < 0) {
      throw insufficientFunds();
    }

    // Apply debit
    wallet.applyDebit(normalizedAmount, now);
    walletRepository.save(wallet);

    // Create ledger entry with game fields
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
    String responseBody = serializeResponse(response);

    // Save/renew idempotency record
    if (existing.isPresent()) {
      existing.get().renew(requestHash, responseBody, now, now.plus(IDEMPOTENCY_RETENTION));
      idempotencyRecordRepository.save(existing.get());
    } else {
      idempotencyRecordRepository.save(
          new IdempotencyRecord(
              wallet.getId(),
              idempotencyKey,
              requestHash,
              HttpStatus.OK.value(),
              responseBody,
              now,
              now.plus(IDEMPOTENCY_RETENTION)));
    }

    return response;
  }

  /**
   * Internal game service payout credit (PAYOUT). Two-tier idempotency: Tier 1
   * (idempotency_records, 24h) then Tier 2 (permanent ledger dedup). Requires prior settled WAGER
   * matching (wallet_id, external_reference_id, game_id). SELF_EXCLUDED settlement allowed within
   * 48h window from wager.createdAt.
   */
  @Transactional
  public WalletTransactionResponse creditGamePayout(
      UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(WalletTransactionService::unauthorized);

    Wallet wallet =
        walletRepository
            .findByPlayerIdForUpdate(playerId)
            .orElseThrow(() -> invariantViolation(playerId));

    Instant now = clock.instant();
    BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.UNNECESSARY);

    // Tier 1: Check non-expired idempotency_records
    String requestHash =
        requestHash(TransactionType.PAYOUT, normalizedAmount, gameId, externalReferenceId);
    IdempotencyRecord.Id recordId = new IdempotencyRecord.Id(wallet.getId(), idempotencyKey);
    Optional<IdempotencyRecord> existing = idempotencyRecordRepository.findById(recordId);
    if (existing.isPresent() && existing.get().getExpiresAt().isAfter(now)) {
      if (!existing.get().getRequestHash().equals(requestHash)) {
        throw idempotencyConflict();
      }
      return deserializeResponse(existing.get().getResponseBody());
    }

    // Tier 2: Check permanent ledger dedup for PAYOUT
    Optional<LedgerEntry> existingPayout =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.PAYOUT);
    if (existingPayout.isPresent()) {
      LedgerEntry entry = existingPayout.get();
      String entryGameId = entry.getGameId();
      if (entryGameId == null
          || entry.getAmount().compareTo(normalizedAmount) != 0
          || !entryGameId.equals(gameId)) {
        throw externalReferenceConflict();
      }
      // Exact match: reconstruct and return original receipt (zero DB writes)
      LOG.info(
          "PAYOUT Tier 2 replay: walletId={}, externalReferenceId={}, serviceId={}",
          wallet.getId(),
          externalReferenceId,
          serviceId);
      return WalletTransactionResponse.fromLedgerEntry(entry);
    }

    // Verify prior settled WAGER exists with matching gameId
    Optional<LedgerEntry> priorWager =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, TransactionType.WAGER);
    if (priorWager.isEmpty()) {
      throw wagerNotFound();
    }
    LedgerEntry wagerEntry = priorWager.get();
    String wagerGameId = wagerEntry.getGameId();
    if (wagerGameId == null || !wagerGameId.equals(gameId)) {
      throw gameMismatch();
    }

    // Handle SELF_EXCLUDED settlement window (48h from wager.createdAt)
    if (player.getStatus() == PlayerStatus.SELF_EXCLUDED) {
      long payoutWindowHours =
          48; // TODO: make configurable via casino.wallet.self-excluded-payout-window-hours
      if (now.isAfter(wagerEntry.getCreatedAt().plus(Duration.ofHours(payoutWindowHours)))) {
        throw payoutWindowExpired();
      }
    } else if (player.getStatus() != PlayerStatus.ACTIVE) {
      // Only ACTIVE and SELF_EXCLUDED are eligible for PAYOUT
      throw new CasinoException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Forbidden",
          "Player status not eligible for payout settlement.");
    }

    // Apply credit
    wallet.applyCredit(normalizedAmount, now);
    walletRepository.save(wallet);

    // Create ledger entry with game fields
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
    ledgerEntryRepository.save(entry);

    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    String responseBody = serializeResponse(response);

    // Save/renew idempotency record
    if (existing.isPresent()) {
      existing.get().renew(requestHash, responseBody, now, now.plus(IDEMPOTENCY_RETENTION));
      idempotencyRecordRepository.save(existing.get());
    } else {
      idempotencyRecordRepository.save(
          new IdempotencyRecord(
              wallet.getId(),
              idempotencyKey,
              requestHash,
              HttpStatus.OK.value(),
              responseBody,
              now,
              now.plus(IDEMPOTENCY_RETENTION)));
    }

    return response;
  }

  /**
   * Read-only ledger entry lookup for reconciliation (GET /ledger-entries). Zero FOR UPDATE locks,
   * leak-free 404 on cross-game mismatch.
   */
  @Transactional(readOnly = true)
  public WalletTransactionResponse getLedgerEntry(
      UUID playerId, String externalReferenceId, TransactionType type, String gameId) {
    Wallet wallet =
        walletRepository.findByPlayerId(playerId).orElseThrow(() -> playerNotFound(playerId));

    Optional<LedgerEntry> entry =
        ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(
            wallet.getId(), externalReferenceId, type);
    if (entry.isEmpty()) {
      throw ledgerEntryNotFound();
    }
    String entryGameId = entry.get().getGameId();
    if (entryGameId == null || !entryGameId.equals(gameId)) {
      throw ledgerEntryNotFound();
    }
    return WalletTransactionResponse.fromLedgerEntry(entry.get());
  }

  static String requestHash(TransactionType type, BigDecimal amount) {
    String payload =
        type.name() + "|" + amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm not available", ex);
    }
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
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm not available", ex);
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

  private static IllegalStateException invariantViolation(UUID playerId) {
    // PD-1 pattern (PR #35): server-side log carries playerId; exception message stays static.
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

  private static CasinoException idempotencyConflict() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "IDEMPOTENCY_KEY_CONFLICT",
        "Idempotency Key Conflict",
        "Idempotency-Key was already used with a different payload.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException externalReferenceConflict() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "EXTERNAL_REFERENCE_CONFLICT",
        "External Reference Conflict",
        "External reference ID already used with a different amount or gameId.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException insufficientFunds() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "INSUFFICIENT_FUNDS",
        "Insufficient Funds",
        "Requested wager exceeds available play-money balance.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException wagerNotFound() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "WAGER_NOT_FOUND",
        "Wager Not Found",
        "No prior settled wager found for this external reference ID.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException gameMismatch() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "GAME_MISMATCH",
        "Game Mismatch",
        "Payout gameId does not match the prior wager's gameId.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException payoutWindowExpired() {
    return new CasinoException(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "PAYOUT_WINDOW_EXPIRED",
        "Payout Window Expired",
        "Payout for self-excluded player exceeds the allowed settlement window.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException playerNotFound(UUID playerId) {
    LOG.debug("Player not found for internal wallet lookup: playerId={}", playerId);
    return new CasinoException(
        HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player Not Found", "Player was not found.");
  }

  @SuppressWarnings("UnusedMethod")
  private static CasinoException ledgerEntryNotFound() {
    return new CasinoException(
        HttpStatus.NOT_FOUND,
        "LEDGER_ENTRY_NOT_FOUND",
        "Ledger Entry Not Found",
        "No settled ledger entry found matching the provided criteria.");
  }
}
