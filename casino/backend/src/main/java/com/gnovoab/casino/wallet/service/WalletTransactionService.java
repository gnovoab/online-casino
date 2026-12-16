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
 * Transactional deposit write path (ADR-002): locks {@code players} then {@code wallets} ({@code
 * SELECT ... FOR UPDATE}), re-verifies {@code ACTIVE} under the player lock before crediting (PR
 * #35 Tier-2 guardrail), then applies 24h idempotency replay/conflict (specs §5) and appends
 * balance + ledger + marker atomically. Lock-timeout rollback (board #41) leaves no tombstone.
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
}
