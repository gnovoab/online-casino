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
 *
 * <p>Global lock order across flows: {@code advisory(identity_hash)} -&gt; {@code players} -&gt;
 * {@code wallets} / {@code refresh_tokens} / {@code compliance_audit_logs}.
 */
@Service
public class RegistrationTransactionService {

  private final PlayerRepository playerRepository;
  private final SelfExclusionRepository selfExclusionRepository;
  private final ComplianceAuditLogRepository complianceAuditLogRepository;
  private final WalletProvisioningPort walletProvisioningPort;
  private final IdentityHashAdvisoryLock identityHashAdvisoryLock;
  private final Clock clock;

  public RegistrationTransactionService(
      PlayerRepository playerRepository,
      SelfExclusionRepository selfExclusionRepository,
      ComplianceAuditLogRepository complianceAuditLogRepository,
      WalletProvisioningPort walletProvisioningPort,
      IdentityHashAdvisoryLock identityHashAdvisoryLock,
      Clock clock) {
    this.playerRepository = playerRepository;
    this.selfExclusionRepository = selfExclusionRepository;
    this.complianceAuditLogRepository = complianceAuditLogRepository;
    this.walletProvisioningPort = walletProvisioningPort;
    this.identityHashAdvisoryLock = identityHashAdvisoryLock;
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
   * Acquires {@code advisory(identity_hash)} first, then atomically re-checks internal
   * self-exclusion (closing the TOCTOU window after the external GAMSTOP call), persists the ACTIVE
   * player, provisions the 0.00 PLAY wallet, and records the GAMSTOP compliance audit entry in one
   * ACID transaction.
   *
   * <p>Global lock order: {@code advisory(identity_hash)} -&gt; {@code players} -&gt; {@code
   * wallets} / {@code refresh_tokens} / {@code compliance_audit_logs}. The registration side now
   * acquires {@link IdentityHashAdvisoryLock} before the self-exclusion re-check and player insert.
   * Future Slice 1.4 self-exclusion creation must also acquire the same {@link
   * IdentityHashAdvisoryLock} at the start of its write transaction (before locking {@code players}
   * and inserting into {@code self_exclusions}) to close the remaining {@code READ COMMITTED}
   * write-skew window.
   */
  @Transactional
  public RegistrationCommit commitRegistration(
      RegistrationDetails details, String correlationId, ComplianceOutcome gamstopAuditOutcome) {
    // Acquire transaction-scoped advisory lock first so the self-exclusion re-check and player
    // insert are serialized for this identity hash.
    identityHashAdvisoryLock.acquireForTransaction(details.identityHash());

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
