package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.domain.ComplianceAuditLog;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.wallet.service.WalletProvisioningPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles all transactional database operations for player registration. Intentionally has zero
 * dependency on external compliance adapters (enforced by ArchUnit).
 */
@Service
public class RegistrationTransactionService {

  private final PlayerRepository playerRepository;
  private final SelfExclusionRepository selfExclusionRepository;
  private final ComplianceAuditLogRepository complianceAuditLogRepository;
  private final WalletProvisioningPort walletProvisioningPort;
  private final Clock clock;

  public RegistrationTransactionService(
      PlayerRepository playerRepository,
      SelfExclusionRepository selfExclusionRepository,
      ComplianceAuditLogRepository complianceAuditLogRepository,
      WalletProvisioningPort walletProvisioningPort,
      Clock clock) {
    this.playerRepository = playerRepository;
    this.selfExclusionRepository = selfExclusionRepository;
    this.complianceAuditLogRepository = complianceAuditLogRepository;
    this.walletProvisioningPort = walletProvisioningPort;
    this.clock = clock;
  }

  public record RegistrationDetails(
      String firstName,
      String lastName,
      LocalDate dateOfBirth,
      String addressLine1,
      String city,
      String postcode,
      String country,
      String emailNormalized,
      String username,
      String passwordHash,
      String identityHash) {}

  public sealed interface RegistrationCommit {
    record Created(Player player) implements RegistrationCommit {}

    record Excluded() implements RegistrationCommit {}
  }

  @Transactional(readOnly = true)
  public boolean existsByEmailOrUsername(String emailNormalized, String username) {
    return playerRepository.existsByEmailOrUsernameIgnoreCase(emailNormalized, username);
  }

  @Transactional(readOnly = true)
  public boolean hasActiveInternalSelfExclusion(String emailNormalized, String identityHash) {
    return selfExclusionRepository.existsActiveByEmailOrIdentityHash(
        emailNormalized, identityHash, clock.instant());
  }

  @Transactional
  public void recordRejectedComplianceAudit(
      String correlationId, ComplianceCheckType checkType, ComplianceOutcome outcome) {
    complianceAuditLogRepository.save(
        new ComplianceAuditLog(
            UUID.randomUUID(), correlationId, checkType, outcome, null, clock.instant()));
  }

  /**
   * Atomically re-checks internal self-exclusion (closing the TOCTOU window after the external
   * GAMSTOP call), persists the ACTIVE player, provisions the 0.00 PLAY wallet, and records the
   * GAMSTOP compliance audit entry in one ACID transaction.
   *
   * <p>Concurrency note (M-1): Under PostgreSQL {@code READ COMMITTED}, a residual write-skew
   * window exists if future Slice 1.4 self-exclusion creation inserts a {@code self_exclusions} row
   * concurrently with this commit for the same {@code identityHash} under a different email. Slice
   * 1.4 must serialize both flows with {@code pg_advisory_xact_lock(hashtext(identityHash))} and
   * enforce an {@code identityHash} check at login time as defense-in-depth.
   */
  @Transactional
  public RegistrationCommit commitRegistration(
      RegistrationDetails details, String correlationId, ComplianceOutcome gamstopAuditOutcome) {
    Instant now = clock.instant();

    if (selfExclusionRepository.existsActiveByEmailOrIdentityHash(
        details.emailNormalized(), details.identityHash(), now)) {
      complianceAuditLogRepository.save(
          new ComplianceAuditLog(
              UUID.randomUUID(),
              correlationId,
              ComplianceCheckType.INTERNAL_SELF_EXCLUSION,
              ComplianceOutcome.EXCLUDED,
              null,
              now));
      return new RegistrationCommit.Excluded();
    }

    Player player =
        new Player(
            UUID.randomUUID(),
            details.firstName(),
            details.lastName(),
            details.dateOfBirth(),
            details.addressLine1(),
            details.city(),
            details.postcode(),
            details.country(),
            details.emailNormalized(),
            details.username(),
            details.passwordHash(),
            PlayerStatus.ACTIVE,
            now);

    // Flush immediately so unique constraint violations on email/username surface before wallet
    // creation and roll back the transaction cleanly.
    playerRepository.saveAndFlush(player);
    walletProvisioningPort.provisionWallet(player.getId());
    complianceAuditLogRepository.save(
        new ComplianceAuditLog(
            UUID.randomUUID(),
            correlationId,
            ComplianceCheckType.GAMSTOP,
            gamstopAuditOutcome,
            player.getId(),
            now));

    return new RegistrationCommit.Created(player);
  }
}
