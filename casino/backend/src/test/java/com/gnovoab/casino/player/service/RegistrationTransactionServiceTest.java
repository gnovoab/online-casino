package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

@DisplayName("RegistrationTransactionService Unit Tests")
class RegistrationTransactionServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

  private PlayerRepository playerRepository;
  private SelfExclusionRepository selfExclusionRepository;
  private ComplianceAuditLogRepository complianceAuditLogRepository;
  private WalletProvisioningPort walletProvisioningPort;
  private IdentityHashAdvisoryLock identityHashAdvisoryLock;
  private RegistrationTransactionService txService;

  @BeforeEach
  void setUp() {
    playerRepository = mock(PlayerRepository.class);
    selfExclusionRepository = mock(SelfExclusionRepository.class);
    complianceAuditLogRepository = mock(ComplianceAuditLogRepository.class);
    walletProvisioningPort = mock(WalletProvisioningPort.class);
    identityHashAdvisoryLock = mock(IdentityHashAdvisoryLock.class);
    txService =
        new RegistrationTransactionService(
            playerRepository,
            selfExclusionRepository,
            complianceAuditLogRepository,
            walletProvisioningPort,
            identityHashAdvisoryLock,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("existsByEmailOrUsername returns true when repository finds a match")
  void existsByEmailOrUsernameReturnsTrue() {
    when(playerRepository.existsByEmailOrUsernameIgnoreCase("a@example.com", "user_a"))
        .thenReturn(true);

    assertThat(txService.existsByEmailOrUsername("a@example.com", "user_a")).isTrue();
  }

  @Test
  @DisplayName("existsByEmailOrUsername returns false when repository finds no match")
  void existsByEmailOrUsernameReturnsFalse() {
    when(playerRepository.existsByEmailOrUsernameIgnoreCase("b@example.com", "user_b"))
        .thenReturn(false);

    assertThat(txService.existsByEmailOrUsername("b@example.com", "user_b")).isFalse();
  }

  @Test
  @DisplayName("hasActiveInternalSelfExclusion returns true when active exclusion matches")
  void hasActiveInternalSelfExclusionReturnsTrue() {
    when(selfExclusionRepository.existsActiveByEmailOrIdentityHash(
            "a@example.com", "hash123", FIXED_NOW))
        .thenReturn(true);

    assertThat(txService.hasActiveInternalSelfExclusion("a@example.com", "hash123")).isTrue();
  }

  @Test
  @DisplayName("hasActiveInternalSelfExclusion returns false when no active exclusion matches")
  void hasActiveInternalSelfExclusionReturnsFalse() {
    when(selfExclusionRepository.existsActiveByEmailOrIdentityHash(
            "b@example.com", "hash456", FIXED_NOW))
        .thenReturn(false);

    assertThat(txService.hasActiveInternalSelfExclusion("b@example.com", "hash456")).isFalse();
  }

  @Test
  @DisplayName("recordRejectedComplianceAudit saves audit entry with null playerId")
  void recordRejectedComplianceAuditSavesNullPlayerId() {
    txService.recordRejectedComplianceAudit(
        "corr-1", ComplianceCheckType.GAMSTOP, ComplianceOutcome.EXCLUDED);

    ArgumentCaptor<ComplianceAuditLog> captor = ArgumentCaptor.forClass(ComplianceAuditLog.class);
    verify(complianceAuditLogRepository).save(captor.capture());
    ComplianceAuditLog saved = captor.getValue();
    assertThat(saved.getId()).isNotNull();
    assertThat(saved.getCorrelationId()).isEqualTo("corr-1");
    assertThat(saved.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
    assertThat(saved.getOutcome()).isEqualTo(ComplianceOutcome.EXCLUDED);
    assertThat(saved.getPlayerId()).isNull();
    assertThat(saved.getCreatedAt()).isEqualTo(FIXED_NOW);
  }

  @Test
  @DisplayName("commitRegistration persists ACTIVE player, provisions wallet, and records audit")
  void commitRegistrationSucceedsAtomically() {
    RegistrationTransactionService.RegistrationDetails details = sampleDetails();
    when(selfExclusionRepository.existsActiveByEmailOrIdentityHash(
            details.emailNormalized(), details.identityHash(), FIXED_NOW))
        .thenReturn(false);
    when(walletProvisioningPort.provisionWallet(any())).thenReturn(UUID.randomUUID());

    RegistrationTransactionService.RegistrationCommit commit =
        txService.commitRegistration(details, "corr-ok", ComplianceOutcome.NOT_EXCLUDED);

    assertThat(commit)
        .isInstanceOf(RegistrationTransactionService.RegistrationCommit.Created.class);
    Player created = ((RegistrationTransactionService.RegistrationCommit.Created) commit).player();
    assertThat(created.getId()).isNotNull();
    assertThat(created.getFirstName()).isEqualTo("Jane");
    assertThat(created.getLastName()).isEqualTo("Doe");
    assertThat(created.getDateOfBirth()).isEqualTo(LocalDate.of(1992, 5, 14));
    assertThat(created.getAddressLine1()).isEqualTo("10 Downing Street");
    assertThat(created.getCity()).isEqualTo("London");
    assertThat(created.getPostcode()).isEqualTo("SW1A 2AA");
    assertThat(created.getCountry()).isEqualTo("GB");
    assertThat(created.getEmail()).isEqualTo("jane@example.com");
    assertThat(created.getUsername()).isEqualTo("jane_doe");
    assertThat(created.getPasswordHash()).isEqualTo("hashed-pw");
    assertThat(created.getStatus()).isEqualTo(PlayerStatus.ACTIVE);
    assertThat(created.getFailedLoginAttempts()).isZero();
    assertThat(created.getCreatedAt()).isEqualTo(FIXED_NOW);

    InOrder order =
        inOrder(
            identityHashAdvisoryLock,
            selfExclusionRepository,
            playerRepository,
            walletProvisioningPort,
            complianceAuditLogRepository);
    order.verify(identityHashAdvisoryLock).acquireForTransaction(details.identityHash());
    order
        .verify(selfExclusionRepository)
        .existsActiveByEmailOrIdentityHash(
            details.emailNormalized(), details.identityHash(), FIXED_NOW);
    order.verify(playerRepository).saveAndFlush(created);
    order.verify(walletProvisioningPort).provisionWallet(created.getId());
    ArgumentCaptor<ComplianceAuditLog> auditCaptor =
        ArgumentCaptor.forClass(ComplianceAuditLog.class);
    order.verify(complianceAuditLogRepository).save(auditCaptor.capture());
    ComplianceAuditLog audit = auditCaptor.getValue();
    assertThat(audit.getId()).isNotNull();
    assertThat(audit.getCorrelationId()).isEqualTo("corr-ok");
    assertThat(audit.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
    assertThat(audit.getOutcome()).isEqualTo(ComplianceOutcome.NOT_EXCLUDED);
    assertThat(audit.getPlayerId()).isEqualTo(created.getId());
    assertThat(audit.getCreatedAt()).isEqualTo(FIXED_NOW);
  }

  @Test
  @DisplayName("commitRegistration aborts without player or wallet if exclusion appeared in-flight")
  void commitRegistrationAbortsWhenExcludedAtCommit() {
    RegistrationTransactionService.RegistrationDetails details = sampleDetails();
    when(selfExclusionRepository.existsActiveByEmailOrIdentityHash(
            details.emailNormalized(), details.identityHash(), FIXED_NOW))
        .thenReturn(true);

    RegistrationTransactionService.RegistrationCommit commit =
        txService.commitRegistration(details, "corr-race", ComplianceOutcome.NOT_EXCLUDED);

    assertThat(commit)
        .isInstanceOf(RegistrationTransactionService.RegistrationCommit.Excluded.class);
    InOrder order = inOrder(identityHashAdvisoryLock, selfExclusionRepository);
    order.verify(identityHashAdvisoryLock).acquireForTransaction(details.identityHash());
    order
        .verify(selfExclusionRepository)
        .existsActiveByEmailOrIdentityHash(
            details.emailNormalized(), details.identityHash(), FIXED_NOW);
    verify(playerRepository, never()).saveAndFlush(any());
    verify(walletProvisioningPort, never()).provisionWallet(any());
    ArgumentCaptor<ComplianceAuditLog> auditCaptor =
        ArgumentCaptor.forClass(ComplianceAuditLog.class);
    verify(complianceAuditLogRepository).save(auditCaptor.capture());
    ComplianceAuditLog audit = auditCaptor.getValue();
    assertThat(audit.getId()).isNotNull();
    assertThat(audit.getCorrelationId()).isEqualTo("corr-race");
    assertThat(audit.getCheckType()).isEqualTo(ComplianceCheckType.INTERNAL_SELF_EXCLUSION);
    assertThat(audit.getOutcome()).isEqualTo(ComplianceOutcome.EXCLUDED);
    assertThat(audit.getPlayerId()).isNull();
    assertThat(audit.getCreatedAt()).isEqualTo(FIXED_NOW);
  }

  private static RegistrationTransactionService.RegistrationDetails sampleDetails() {
    return new RegistrationTransactionService.RegistrationDetails(
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        "jane@example.com",
        "jane_doe",
        "hashed-pw",
        "identity-hash-hex");
  }
}
