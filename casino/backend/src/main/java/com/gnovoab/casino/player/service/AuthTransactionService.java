package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.domain.ComplianceAuditLog;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.IdentityHashService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles all transactional database operations for authentication and session management.
 * Intentionally has zero dependency on external compliance adapters (enforced by ArchUnit).
 *
 * <p>Global lock order across flows: {@code advisory(identity_hash)} -&gt; {@code players} -&gt;
 * {@code wallets} / {@code self_exclusions} / {@code refresh_tokens} / {@code
 * compliance_audit_logs}. Login, refresh, registration, and self-exclusion all follow this order.
 */
@Service
public class AuthTransactionService {

  public static final int MAX_FAILED_ATTEMPTS = 5;
  public static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);

  private final PlayerRepository playerRepository;
  private final RefreshTokenRepository refreshTokenRepository;
  private final SelfExclusionRepository selfExclusionRepository;
  private final ComplianceAuditLogRepository complianceAuditLogRepository;
  private final IdentityHashService identityHashService;
  private final Clock clock;

  public AuthTransactionService(
      PlayerRepository playerRepository,
      RefreshTokenRepository refreshTokenRepository,
      SelfExclusionRepository selfExclusionRepository,
      ComplianceAuditLogRepository complianceAuditLogRepository,
      IdentityHashService identityHashService,
      Clock clock) {
    this.playerRepository = playerRepository;
    this.refreshTokenRepository = refreshTokenRepository;
    this.selfExclusionRepository = selfExclusionRepository;
    this.complianceAuditLogRepository = complianceAuditLogRepository;
    this.identityHashService = identityHashService;
    this.clock = clock;
  }

  /**
   * Outcome of reserving one login attempt. When {@code allowed} is false, the account is locked.
   */
  public record AttemptReservation(boolean allowed, @Nullable Instant lockedUntil) {}

  /** Outcome of committing a successful login under the player lock. */
  public sealed interface LoginCommit {
    record Issued(@Nullable Instant previousLastLoginAt) implements LoginCommit {}

    record Excluded() implements LoginCommit {}
  }

  @Transactional(readOnly = true)
  public Optional<Player> findPlayerByIdentifier(String identifier) {
    return playerRepository.findByEmailOrUsernameIgnoreCase(identifier);
  }

  /**
   * Reserves one login attempt under the player row lock, before the password is verified. The lock
   * decision is made here rather than on a stale snapshot, so parallel guesses cannot exceed the
   * threshold. The 5th attempt is allowed through and locks the account for subsequent attempts. A
   * successful login clears the counter via {@link #clearFailedLogins}.
   */
  @Transactional
  public AttemptReservation reserveLoginAttempt(UUID playerId, Instant now) {
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(() -> new IllegalStateException("Player not found: " + playerId));

    Instant lockedUntil = player.getLockedUntil();
    if (lockedUntil != null && lockedUntil.isAfter(now)) {
      return new AttemptReservation(false, lockedUntil);
    }
    if (lockedUntil != null) {
      // Lock expired: start a fresh window instead of re-locking on the next failure (M4).
      player.setFailedLoginAttempts(0);
      player.setLockedUntil(null);
    }

    int attempts = player.getFailedLoginAttempts() + 1;
    player.setFailedLoginAttempts(attempts);
    if (attempts >= MAX_FAILED_ATTEMPTS) {
      player.setLockedUntil(now.plus(LOCKOUT_DURATION));
    }
    playerRepository.save(player);
    return new AttemptReservation(true, null);
  }

  @Transactional
  public void clearFailedLogins(UUID playerId) {
    // Row lock prevents erasing a lock set by a concurrent reservation (lost update).
    playerRepository
        .findByIdForUpdate(playerId)
        .ifPresent(player -> {
          if (player.getFailedLoginAttempts() > 0 || player.getLockedUntil() != null) {
            player.setFailedLoginAttempts(0);
            player.setLockedUntil(null);
            playerRepository.save(player);
          }
        });
  }

  @Transactional(readOnly = true)
  public boolean hasActiveInternalSelfExclusion(UUID playerId, String email, String identityHash) {
    return selfExclusionRepository.existsActiveForPlayer(
        playerId, email.toLowerCase(Locale.ROOT), identityHash, clock.instant());
  }

  @Transactional
  public void recordComplianceAudit(
      String correlationId,
      ComplianceCheckType checkType,
      ComplianceOutcome outcome,
      @Nullable UUID playerId) {
    complianceAuditLogRepository.save(
        new ComplianceAuditLog(
            UUID.randomUUID(), correlationId, checkType, outcome, playerId, clock.instant()));
  }

  @Transactional
  public void transitionToSelfExcludedAndRevokeTokens(
      UUID playerId,
      String correlationId,
      ComplianceCheckType checkType,
      ComplianceOutcome outcome) {
    Instant now = clock.instant();
    playerRepository
        .findByIdForUpdate(playerId)
        .ifPresent(player -> {
          player.setStatus(PlayerStatus.SELF_EXCLUDED);
          playerRepository.save(player);
        });
    refreshTokenRepository.revokeAllActiveByPlayerId(playerId, now);
    complianceAuditLogRepository.save(
        new ComplianceAuditLog(
            UUID.randomUUID(), correlationId, checkType, outcome, playerId, now));
  }

  /**
   * Commits a successful login under the player lock. Re-checks internal self-exclusion against the
   * locked row, so an exclusion that committed during the GAMSTOP call is honored.
   *
   * <p>BR-SE-3 expiry reactivation: a {@code SELF_EXCLUDED} player reaches this method only after
   * the live GAMSTOP check passed fail-closed (AuthService runs it outside this transaction). If
   * the locked-row re-check finds no covering record ({@code expires_at IS NULL OR expires_at >
   * now}) — i.e. all of the player's internal exclusions have expired ({@code expires_at <= now}),
   * or the exclusion is GAMSTOP-origin with no internal record — the expired records are marked
   * inactive, the player transitions back to {@code ACTIVE}, and the session is issued, all in this
   * transaction. Deferring the marking into this commit (rather than before the GAMSTOP call) keeps
   * a GAMSTOP failure (403/503) free of partial state: status and records change only on a login
   * that actually succeeds. A covering record (temporary exclusion still running, or {@code
   * PERMANENT} per BR-SE-4) still returns {@link LoginCommit.Excluded}. Lock order is unchanged:
   * {@code players} row lock first, then {@code self_exclusions}.
   *
   * <p>{@code expiryReactivationCandidate} pins eligibility to the status AuthService observed at
   * its pre-check, before the GAMSTOP call. A player who was {@code ACTIVE} at that point but was
   * flipped to {@code SELF_EXCLUDED} while GAMSTOP was in flight is <em>not</em> reactivated here
   * (C4): only a player already {@code SELF_EXCLUDED} at pre-check with no covering record may
   * transition back to {@code ACTIVE}.
   */
  @Transactional
  public LoginCommit commitLogin(
      UUID playerId,
      String identityHash,
      String tokenHash,
      UUID familyId,
      Instant expiresAt,
      boolean expiryReactivationCandidate) {
    Instant now = clock.instant();
    Player player =
        playerRepository
            .findByIdForUpdate(playerId)
            .orElseThrow(() -> new IllegalStateException("Player not found: " + playerId));

    if (selfExclusionRepository.existsActiveForPlayer(
        playerId, player.getEmail().toLowerCase(Locale.ROOT), identityHash, now)) {
      return new LoginCommit.Excluded();
    }

    if (player.getStatus() == PlayerStatus.SELF_EXCLUDED) {
      if (!expiryReactivationCandidate) {
        return new LoginCommit.Excluded();
      }
      selfExclusionRepository.expireActiveByPlayerId(playerId, now);
      player.setStatus(PlayerStatus.ACTIVE);
    } else if (player.getStatus() != PlayerStatus.ACTIVE) {
      return new LoginCommit.Excluded();
    }

    Instant previousLastLoginAt = player.getLastLoginAt();
    player.setLastLoginAt(now);
    playerRepository.save(player);

    refreshTokenRepository.save(
        new RefreshToken(UUID.randomUUID(), playerId, tokenHash, familyId, expiresAt, now));
    return new LoginCommit.Issued(previousLastLoginAt);
  }

  /**
   * Rotates a refresh token. Concurrent rotations of the same token serialize on the player row, so
   * exactly one succeeds and the other is treated as reuse.
   */
  @Transactional
  public RefreshRotationResult rotateRefreshToken(
      String oldTokenHash, String newTokenHash, Instant newExpiresAt) {
    Instant now = clock.instant();

    // Step 1: find the owner without loading the RefreshToken entity (see repository note).
    Optional<UUID> ownerId = refreshTokenRepository.findPlayerIdByTokenHash(oldTokenHash);
    if (ownerId.isEmpty()) {
      return new RefreshRotationResult.Invalid();
    }
    UUID playerId = ownerId.get();

    // Step 2: lock the player first, so concurrent rotations serialize here.
    Optional<Player> playerOpt = playerRepository.findByIdForUpdate(playerId);
    if (playerOpt.isEmpty()) {
      return new RefreshRotationResult.Invalid();
    }
    Player player = playerOpt.get();

    // Step 3: load the token only after the lock, so the revoked state is fresh.
    Optional<RefreshToken> found = refreshTokenRepository.findByTokenHash(oldTokenHash);
    if (found.isEmpty()) {
      return new RefreshRotationResult.Invalid();
    }
    RefreshToken existing = found.get();

    if (existing.isRevoked()) {
      refreshTokenRepository.revokeAllActiveByPlayerId(playerId, now);
      return new RefreshRotationResult.ReuseDetected(playerId);
    }

    if (!existing.getExpiresAt().isAfter(now)) {
      return new RefreshRotationResult.Invalid();
    }

    if (player.getStatus() != PlayerStatus.ACTIVE
        || selfExclusionRepository.existsActiveForPlayer(
            playerId,
            player.getEmail().toLowerCase(Locale.ROOT),
            identityHashService.computeHash(
                player.getFirstName(),
                player.getLastName(),
                player.getDateOfBirth(),
                player.getPostcode()),
            now)) {
      refreshTokenRepository.revokeAllActiveByPlayerId(playerId, now);
      return new RefreshRotationResult.PlayerExcluded();
    }

    existing.setRevokedAt(now);
    refreshTokenRepository.save(existing);

    refreshTokenRepository.save(
        new RefreshToken(
            UUID.randomUUID(), playerId, newTokenHash, existing.getFamilyId(), newExpiresAt, now));

    return new RefreshRotationResult.Rotated(
        playerId, player.getUsername(), player.getLastLoginAt());
  }

  @Transactional
  public void revokeRefreshToken(String tokenHash) {
    Instant now = clock.instant();
    Optional<UUID> ownerId = refreshTokenRepository.findPlayerIdByTokenHash(tokenHash);
    if (ownerId.isEmpty()) {
      return;
    }
    playerRepository.findByIdForUpdate(ownerId.get());
    refreshTokenRepository
        .findByTokenHash(tokenHash)
        .filter(rt -> !rt.isRevoked())
        .ifPresent(rt -> {
          rt.setRevokedAt(now);
          refreshTokenRepository.save(rt);
        });
  }

  public sealed interface RefreshRotationResult {
    record Rotated(UUID playerId, String username, @Nullable Instant lastLoginAt)
        implements RefreshRotationResult {}

    record Invalid() implements RefreshRotationResult {}

    record ReuseDetected(UUID playerId) implements RefreshRotationResult {}

    record PlayerExcluded() implements RefreshRotationResult {}
  }
}
