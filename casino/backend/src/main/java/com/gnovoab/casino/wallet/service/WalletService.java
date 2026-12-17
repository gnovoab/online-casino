package com.gnovoab.casino.wallet.service;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only wallet balance lookup for {@code GET /v1/wallets/me}.
 *
 * <p>The {@code playerId} always comes from the verified JWT subject (see {@code BR-WAL-4}); it is
 * never accepted from the client. {@link
 * com.gnovoab.casino.shared.security.JwtAuthenticationFilter} already rejects unauthenticated (401)
 * and {@code SELF_EXCLUDED} (403) callers before the controller. The status re-check via {@link
 * PlayerAccessStatusPort} is defence in depth mirroring {@code PlayerProfileService} (#18): it
 * narrows the filter-to-load window in which the player's status could flip, but a residual
 * post-snapshot window remains (own-data read, microseconds).
 *
 * <p>Every registered player is provisioned a {@code 0.00} PLAY wallet atomically at registration
 * (spec §1; {@link WalletProvisioningService} MUST-propagation, {@code UNIQUE player_id}), so a
 * missing wallet row for an {@code ACTIVE} player is data corruption, not a client-visible state:
 * it surfaces as a {@code 500} via {@link IllegalStateException} (generic handler + ERROR stack
 * log), never a client-facing {@code 404}, and this read endpoint never creates or synthesizes a
 * wallet. (Owner decision recorded on board #22, 2026-12-15; specs/wallet.md §2.1 and
 * openapi-phase-1.yaml do not pin this case — contract backfill is a follow-up. See the CR-1
 * correction comment on PR #35.)
 */
@Service
public class WalletService {

  private static final Logger LOG = LoggerFactory.getLogger(WalletService.class);

  private final WalletRepository walletRepository;
  private final PlayerAccessStatusPort playerAccessStatusPort;
  private final WalletTransactionService walletTransactionService;

  public WalletService(
      WalletRepository walletRepository,
      PlayerAccessStatusPort playerAccessStatusPort,
      WalletTransactionService walletTransactionService) {
    this.walletRepository = walletRepository;
    this.playerAccessStatusPort = playerAccessStatusPort;
    this.walletTransactionService = walletTransactionService;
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
    if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 128) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Header 'Idempotency-Key' is required and must be 8-128 characters.");
    }
    return walletTransactionService.deposit(playerId, idempotencyKey, amount);
  }

  /**
   * Internal game service wager debit (POST /v1/internal/wallets/{playerId}/wagers). Pre-conditions
   * validated by controller: non-null principal, gameId allowed, amount bounds, strict regexes on
   * idempotencyKey/externalReferenceId/gameId.
   *
   * <p>Phase 2+ feature — not implemented in Phase 1.
   */
  public WalletTransactionResponse debitGameWager(
      UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    throw new UnsupportedOperationException("Phase 2+ feature: game wager debit not implemented");
  }

  /**
   * Internal game service payout credit (POST /v1/internal/wallets/{playerId}/payouts).
   * Pre-conditions validated by controller: non-null principal, gameId allowed, amount bounds,
   * strict regexes on idempotencyKey/externalReferenceId/gameId.
   *
   * <p>Phase 2+ feature — not implemented in Phase 1.
   */
  public WalletTransactionResponse creditGamePayout(
      UUID playerId,
      String idempotencyKey,
      BigDecimal amount,
      String externalReferenceId,
      String gameId,
      String serviceId) {
    throw new UnsupportedOperationException("Phase 2+ feature: game payout credit not implemented");
  }

  /**
   * Internal game service read-only ledger lookup (GET
   * /v1/internal/wallets/{playerId}/ledger-entries). Pre-conditions validated by controller:
   * non-null principal, gameId allowed, strict regexes. Runs under @Transactional(readOnly = true)
   * with zero FOR UPDATE locks.
   *
   * <p>Phase 2+ feature — not implemented in Phase 1.
   */
  @Transactional(readOnly = true)
  public WalletTransactionResponse getLedgerEntry(
      UUID playerId, String externalReferenceId, TransactionType type, String gameId) {
    throw new UnsupportedOperationException(
        "Phase 2+ feature: ledger entry lookup not implemented");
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
