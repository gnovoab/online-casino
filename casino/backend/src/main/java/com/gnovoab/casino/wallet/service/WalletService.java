package com.gnovoab.casino.wallet.service;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.repository.WalletRepository;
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

  public WalletService(
      WalletRepository walletRepository, PlayerAccessStatusPort playerAccessStatusPort) {
    this.walletRepository = walletRepository;
    this.playerAccessStatusPort = playerAccessStatusPort;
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
