package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.domain.ComplianceAuditLog;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.domain.SelfExclusionResponse;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional writes for self-exclusion. Global lock order: {@code advisory(identity_hash)} -&gt;
 * {@code players} -&gt; {@code wallets} / {@code self_exclusions} / {@code refresh_tokens} / {@code
 * compliance_audit_logs} (ADR-002).
 */
@Service
public class SelfExclusionTransactionService {

  private final PlayerRepository playerRepository;
  private final SelfExclusionRepository selfExclusionRepository;
  private final RefreshTokenRepository refreshTokenRepository;
  private final ComplianceAuditLogRepository complianceAuditLogRepository;
  private final IdentityHashAdvisoryLock identityHashAdvisoryLock;
  private final Clock clock;

  public SelfExclusionTransactionService(
      PlayerRepository playerRepository,
      SelfExclusionRepository selfExclusionRepository,
      RefreshTokenRepository refreshTokenRepository,
      ComplianceAuditLogRepository complianceAuditLogRepository,
      IdentityHashAdvisoryLock identityHashAdvisoryLock,
      Clock clock) {
    this.playerRepository = playerRepository;
    this.selfExclusionRepository = selfExclusionRepository;
    this.refreshTokenRepository = refreshTokenRepository;
    this.complianceAuditLogRepository = complianceAuditLogRepository;
    this.identityHashAdvisoryLock = identityHashAdvisoryLock;
    this.clock = clock;
  }

  public sealed interface SelfExclusionActivation {
    record Activated(SelfExclusionResponse response) implements SelfExclusionActivation {}

    record AlreadyExcluded() implements SelfExclusionActivation {}

    record PlayerNotFound() implements SelfExclusionActivation {}
  }

  @Transactional(readOnly = true)
  public Optional<Player> findPlayerById(UUID playerId) {
    return playerRepository.findById(playerId);
  }

  @Transactional
  public SelfExclusionActivation activateSelfExclusion(
      UUID playerId, String identityHash, SelfExclusionDuration duration, String correlationId) {
    identityHashAdvisoryLock.acquireForTransaction(identityHash);
    Optional<Player> playerOpt = playerRepository.findByIdForUpdate(playerId);
    if (playerOpt.isEmpty()) {
      return new SelfExclusionActivation.PlayerNotFound();
    }
    Player player = playerOpt.get();
    if (player.getStatus() != PlayerStatus.ACTIVE) {
      return new SelfExclusionActivation.AlreadyExcluded();
    }
    Instant now = clock.instant();
    Instant expiresAt = duration.computeExpiresAt(now);
    UUID exclusionId = UUID.randomUUID();
    selfExclusionRepository.save(
        new SelfExclusion(
            exclusionId,
            playerId,
            player.getEmail().trim().toLowerCase(Locale.ROOT),
            identityHash,
            duration.name(),
            now,
            expiresAt,
            true,
            now));
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.save(player);
    refreshTokenRepository.revokeAllActiveByPlayerId(playerId, now);
    complianceAuditLogRepository.save(
        new ComplianceAuditLog(
            UUID.randomUUID(),
            correlationId,
            ComplianceCheckType.INTERNAL_SELF_EXCLUSION,
            ComplianceOutcome.SELF_EXCLUSION_ACTIVATED,
            playerId,
            now));
    return new SelfExclusionActivation.Activated(
        new SelfExclusionResponse(exclusionId, duration, now, expiresAt));
  }
}
