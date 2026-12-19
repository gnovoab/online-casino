package com.gnovoab.casino.wallet.service;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.RefundReason;
import com.gnovoab.casino.wallet.domain.TransactionPageResponse;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Wallet orchestration for player-facing read/deposit/history paths and validated internal game
 * service operations. Player JWT identity is always derived from the verified subject; internal
 * operations are pre-authorized by the isolated service chain and validated here before the
 * transactional write/read path.
 */
@Service
public class WalletService {

  private static final Logger LOG = LoggerFactory.getLogger(WalletService.class);
  private static final Pattern GAME_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
  private static final Pattern EXTERNAL_REFERENCE_PATTERN =
      Pattern.compile("^[A-Za-z0-9._:/-]{1,128}$");
  private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[\\x21-\\x7E]{8,128}$");
  private static final BigDecimal MIN_GAME_AMOUNT = new BigDecimal("0.01");
  private static final BigDecimal MAX_REFUND_AMOUNT = new BigDecimal("99999999999999999.99");

  private final WalletRepository walletRepository;
  private final PlayerAccessStatusPort playerAccessStatusPort;
  private final WalletTransactionService walletTransactionService;
  private final WalletProperties walletProperties;

  public WalletService(
      WalletRepository walletRepository,
      PlayerAccessStatusPort playerAccessStatusPort,
      WalletTransactionService walletTransactionService,
      WalletProperties walletProperties) {
    this.walletRepository = walletRepository;
    this.playerAccessStatusPort = playerAccessStatusPort;
    this.walletTransactionService = walletTransactionService;
    this.walletProperties = walletProperties;
  }

  @Transactional(readOnly = true)
  public WalletResponse getMyWallet(@Nullable UUID playerId) {
    if (playerId == null) {
      throw unauthorized();
    }
    PlayerAccessStatusPort.AccessStatus status = playerAccessStatusPort.lookupStatus(playerId);
    if (status == PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED) {
      throw selfExcluded();
    }
    if (status != PlayerAccessStatusPort.AccessStatus.ACTIVE) {
      throw unauthorized();
    }
    Wallet wallet =
        walletRepository.findByPlayerId(playerId).orElseThrow(() -> invariantViolation(playerId));
    return WalletResponse.fromWallet(wallet);
  }

  /**
   * Deposit orchestration: fail-closed header/principal validation here (outside the transaction,
   * no locks held), then delegate to the transactional write path, which re-verifies ACTIVE status
   * under the players row lock. Amount bounds/scale are enforced by bean validation on {@code
   * WalletMutationRequest} at the controller (AC-WAL-5).
   */
  public WalletTransactionResponse deposit(
      @Nullable UUID playerId, @Nullable String idempotencyKey, BigDecimal amount) {
    if (playerId == null) {
      throw unauthorized();
    }
    return walletTransactionService.deposit(
        playerId, requireIdempotencyKeyHeader(idempotencyKey), amount);
  }

  /**
   * Withdrawal orchestration: fail-closed header/principal validation here (outside the
   * transaction, no locks held), then delegate to the transactional write path, which re-verifies
   * ACTIVE status under the players row lock and debits only when the balance covers the amount
   * (AC-WAL-3/4/8, AC-SE-8). Amount bounds/scale are enforced by bean validation on {@code
   * WalletMutationRequest} at the controller (AC-WAL-5).
   */
  public WalletTransactionResponse withdraw(
      @Nullable UUID playerId, @Nullable String idempotencyKey, BigDecimal amount) {
    if (playerId == null) {
      throw unauthorized();
    }
    return walletTransactionService.withdraw(
        playerId, requireIdempotencyKeyHeader(idempotencyKey), amount);
  }

  /** Internal game service wager debit (POST /v1/internal/wallets/{playerId}/wagers). */
  public WalletTransactionResponse debitGameWager(
      @Nullable UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    if (playerId == null) {
      throw validationError("Request validation failed.");
    }
    validateMutationInputs(idempotencyKey, externalReferenceId, gameId);
    validateAmountBounds(amount, walletProperties.maxWagerAmount());
    return walletTransactionService.debitGameWager(
        playerId, idempotencyKey, amount, externalReferenceId, gameId, serviceId);
  }

  /** Internal game service refund credit (POST /v1/internal/wallets/{playerId}/refunds). */
  public WalletTransactionResponse refundGameWager(
      @Nullable UUID playerId,
      String idempotencyKey,
      @Nullable BigDecimal amount,
      String externalReferenceId,
      String gameId,
      @Nullable RefundReason reason,
      String serviceId) {
    if (playerId == null || reason == null) {
      throw validationError("Request validation failed.");
    }
    validateMutationInputs(idempotencyKey, externalReferenceId, gameId);
    if (amount == null
        || amount.scale() > 2
        || amount.compareTo(MIN_GAME_AMOUNT) < 0
        || amount.compareTo(MAX_REFUND_AMOUNT) > 0) {
      throw validationError("Amount is outside the allowed bounds.");
    }
    return walletTransactionService.refund(
        playerId, idempotencyKey, amount, externalReferenceId, gameId, reason, serviceId);
  }

  /** Internal game service payout credit (POST /v1/internal/wallets/{playerId}/payouts). */
  public WalletTransactionResponse creditGamePayout(
      @Nullable UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    if (playerId == null) {
      throw validationError("Request validation failed.");
    }
    validateMutationInputs(idempotencyKey, externalReferenceId, gameId);
    validateAmountBounds(amount, walletProperties.maxPayoutAmount());
    return walletTransactionService.creditGamePayout(
        playerId, idempotencyKey, amount, externalReferenceId, gameId, serviceId);
  }

  /**
   * Internal game service read-only ledger lookup (GET
   * /v1/internal/wallets/{playerId}/ledger-entries). Runs under a read-only transaction with zero
   * {@code FOR UPDATE} locks.
   */
  @Transactional(readOnly = true)
  public WalletTransactionResponse getLedgerEntry(
      @Nullable UUID playerId,
      String externalReferenceId,
      TransactionType type,
      String gameId,
      @Nullable Set<String> allowedGameIds) {
    if (playerId == null
        || (type != TransactionType.WAGER && type != TransactionType.PAYOUT)
        || !EXTERNAL_REFERENCE_PATTERN.matcher(externalReferenceId).matches()
        || !GAME_ID_PATTERN.matcher(gameId).matches()) {
      throw validationError("Request validation failed.");
    }
    if (allowedGameIds == null || !allowedGameIds.contains(gameId)) {
      throw new CasinoException(
          HttpStatus.FORBIDDEN,
          "GAME_ACCESS_DENIED",
          "Game Access Denied",
          "Authenticated game service is not authorized to access the requested gameId.");
    }
    return walletTransactionService.getLedgerEntry(playerId, externalReferenceId, type, gameId);
  }

  /** Paginated transaction history for the authenticated player (AC-WG-10 / AC-WAL-6). */
  @Transactional(readOnly = true)
  public TransactionPageResponse getMyTransactions(
      @Nullable UUID playerId,
      @Nullable TransactionType type,
      @Nullable Instant from,
      @Nullable Instant to,
      int page,
      int pageSize) {
    if (playerId == null) {
      throw unauthorized();
    }
    PlayerAccessStatusPort.AccessStatus status = playerAccessStatusPort.lookupStatus(playerId);
    if (status == PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED) {
      throw selfExcluded();
    }
    if (status != PlayerAccessStatusPort.AccessStatus.ACTIVE) {
      throw unauthorized();
    }
    if (page < 0 || pageSize < 1 || pageSize > 100) {
      throw validationError("Pagination parameters are out of bounds.");
    }
    if (from != null && to != null && from.isAfter(to)) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "INVALID_DATE_RANGE",
          "Invalid Date Range",
          "The 'from' timestamp must be before or equal to 'to'.");
    }
    Wallet wallet =
        walletRepository.findByPlayerId(playerId).orElseThrow(() -> invariantViolation(playerId));
    return walletTransactionService.getTransactions(wallet.getId(), type, from, to, page, pageSize);
  }

  private static String requireIdempotencyKeyHeader(@Nullable String idempotencyKey) {
    if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 128) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Header 'Idempotency-Key' is required and must be 8-128 characters.");
    }
    return idempotencyKey;
  }

  private void validateMutationInputs(
      String idempotencyKey, String externalReferenceId, String gameId) {
    if (idempotencyKey == null || !IDEMPOTENCY_KEY_PATTERN.matcher(idempotencyKey).matches()) {
      throw validationError("Header 'Idempotency-Key' must match ^[\\x21-\\x7E]{8,128}$.");
    }
    if (externalReferenceId == null
        || !EXTERNAL_REFERENCE_PATTERN.matcher(externalReferenceId).matches()) {
      throw validationError("externalReferenceId must match ^[A-Za-z0-9._:/-]{1,128}$.");
    }
    if (gameId == null || !GAME_ID_PATTERN.matcher(gameId).matches()) {
      throw validationError("gameId must match ^[a-z0-9][a-z0-9-]{0,63}$.");
    }
  }

  private static void validateAmountBounds(BigDecimal amount, BigDecimal maxAmount) {
    if (amount == null || amount.scale() > 2) {
      throw validationError("Amount must have at most 2 decimal places.");
    }
    if (amount.compareTo(MIN_GAME_AMOUNT) < 0 || amount.compareTo(maxAmount) > 0) {
      throw validationError("Amount is outside the allowed bounds.");
    }
  }

  private static CasinoException validationError(String detail) {
    return new CasinoException(
        HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation Failed", detail);
  }

  private static IllegalStateException invariantViolation(UUID playerId) {
    // Server-side log carries the playerId for incident triage (PD-1); the exception message
    // stays static so no identifier can leak into the 500 response body.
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
}
