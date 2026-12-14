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
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

@DisplayName("SelfExclusionTransactionService Unit Tests")
class SelfExclusionTransactionServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T10:35:00Z");
  private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

  private PlayerRepository playerRepository;
  private SelfExclusionRepository selfExclusionRepository;
  private RefreshTokenRepository refreshTokenRepository;
  private ComplianceAuditLogRepository complianceAuditLogRepository;
  private IdentityHashAdvisoryLock identityHashAdvisoryLock;
  private SelfExclusionTransactionService txService;

  @BeforeEach
  void setUp() {
    playerRepository = mock(PlayerRepository.class);
    selfExclusionRepository = mock(SelfExclusionRepository.class);
    refreshTokenRepository = mock(RefreshTokenRepository.class);
    complianceAuditLogRepository = mock(ComplianceAuditLogRepository.class);
    identityHashAdvisoryLock = mock(IdentityHashAdvisoryLock.class);
    txService =
        new SelfExclusionTransactionService(
            playerRepository,
            selfExclusionRepository,
            refreshTokenRepository,
            complianceAuditLogRepository,
            identityHashAdvisoryLock,
            FIXED_CLOCK);
  }

  @Test
  @DisplayName("findPlayerById delegates to PlayerRepository")
  void findPlayerByIdDelegates() {
    Player player = activePlayer(UUID.randomUUID());
    when(playerRepository.findById(player.getId())).thenReturn(Optional.of(player));

    assertThat(txService.findPlayerById(player.getId())).contains(player);
  }

  @Test
  @DisplayName(
      "AC-SE-1: activateSelfExclusion acquires advisory lock then player lock, persists exclusion,"
          + " revokes tokens, and writes audit log")
  void activateSelfExclusionTemporarySucceedsInLockOrder() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.of(player));

    SelfExclusionTransactionService.SelfExclusionActivation result =
        txService.activateSelfExclusion(
            playerId, "id-hash-123", SelfExclusionDuration.SIX_MONTHS, "corr-1");

    assertThat(result)
        .isInstanceOf(SelfExclusionTransactionService.SelfExclusionActivation.Activated.class);
    var activated = (SelfExclusionTransactionService.SelfExclusionActivation.Activated) result;
    assertThat(activated.response().duration()).isEqualTo(SelfExclusionDuration.SIX_MONTHS);
    assertThat(activated.response().startsAt()).isEqualTo(FIXED_NOW);
    assertThat(activated.response().expiresAt()).isEqualTo(Instant.parse("2027-06-11T10:35:00Z"));
    assertThat(player.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);

    InOrder order =
        inOrder(
            identityHashAdvisoryLock,
            playerRepository,
            selfExclusionRepository,
            refreshTokenRepository,
            complianceAuditLogRepository);
    order.verify(identityHashAdvisoryLock).acquireForTransaction("id-hash-123");
    order.verify(playerRepository).findByIdForUpdate(playerId);
    order.verify(selfExclusionRepository).save(any(SelfExclusion.class));
    order.verify(playerRepository).save(player);
    order.verify(refreshTokenRepository).revokeAllActiveByPlayerId(playerId, FIXED_NOW);
    order.verify(complianceAuditLogRepository).save(any(ComplianceAuditLog.class));

    ArgumentCaptor<SelfExclusion> seCaptor = ArgumentCaptor.forClass(SelfExclusion.class);
    verify(selfExclusionRepository).save(seCaptor.capture());
    SelfExclusion saved = seCaptor.getValue();
    assertThat(saved.getId()).isEqualTo(activated.response().selfExclusionId());
    assertThat(saved.getPlayerId()).isEqualTo(playerId);
    assertThat(saved.getEmailNormalized()).isEqualTo("jane@example.com");
    assertThat(saved.getIdentityHash()).isEqualTo("id-hash-123");
    assertThat(saved.getDuration()).isEqualTo("SIX_MONTHS");
    assertThat(saved.getStartsAt()).isEqualTo(FIXED_NOW);
    assertThat(saved.getExpiresAt()).isEqualTo(Instant.parse("2027-06-11T10:35:00Z"));
    assertThat(saved.isActive()).isTrue();
    assertThat(saved.getCreatedAt()).isEqualTo(FIXED_NOW);

    ArgumentCaptor<ComplianceAuditLog> auditCaptor =
        ArgumentCaptor.forClass(ComplianceAuditLog.class);
    verify(complianceAuditLogRepository).save(auditCaptor.capture());
    ComplianceAuditLog audit = auditCaptor.getValue();
    assertThat(audit.getCorrelationId()).isEqualTo("corr-1");
    assertThat(audit.getCheckType()).isEqualTo(ComplianceCheckType.INTERNAL_SELF_EXCLUSION);
    assertThat(audit.getOutcome()).isEqualTo(ComplianceOutcome.SELF_EXCLUSION_ACTIVATED);
    assertThat(audit.getPlayerId()).isEqualTo(playerId);
    assertThat(audit.getCreatedAt()).isEqualTo(FIXED_NOW);
  }

  @Test
  @DisplayName("AC-SE-2: activateSelfExclusion for PERMANENT sets expiresAt to null")
  void activateSelfExclusionPermanentSetsNullExpiresAt() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.of(player));

    SelfExclusionTransactionService.SelfExclusionActivation result =
        txService.activateSelfExclusion(
            playerId, "id-hash-perm", SelfExclusionDuration.PERMANENT, "corr-perm");

    var activated = (SelfExclusionTransactionService.SelfExclusionActivation.Activated) result;
    assertThat(activated.response().duration()).isEqualTo(SelfExclusionDuration.PERMANENT);
    assertThat(activated.response().expiresAt()).isNull();
  }

  @Test
  @DisplayName("activateSelfExclusion returns AlreadyExcluded when player is not ACTIVE under lock")
  void activateSelfExclusionAlreadyExcludedReturnsEarly() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.of(player));

    SelfExclusionTransactionService.SelfExclusionActivation result =
        txService.activateSelfExclusion(
            playerId, "id-hash-123", SelfExclusionDuration.ONE_YEAR, "corr-2");

    assertThat(result)
        .isInstanceOf(
            SelfExclusionTransactionService.SelfExclusionActivation.AlreadyExcluded.class);
    verify(selfExclusionRepository, never()).save(any());
    verify(refreshTokenRepository, never()).revokeAllActiveByPlayerId(any(), any());
    verify(complianceAuditLogRepository, never()).save(any());
  }

  @Test
  @DisplayName("activateSelfExclusion returns PlayerNotFound when player row is absent")
  void activateSelfExclusionPlayerNotFoundReturnsEarly() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.empty());

    SelfExclusionTransactionService.SelfExclusionActivation result =
        txService.activateSelfExclusion(
            playerId, "id-hash-123", SelfExclusionDuration.ONE_YEAR, "corr-3");

    assertThat(result)
        .isInstanceOf(SelfExclusionTransactionService.SelfExclusionActivation.PlayerNotFound.class);
    verify(selfExclusionRepository, never()).save(any());
  }

  private static Player activePlayer(UUID id) {
    return new Player(
        id,
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        "  Jane@Example.com ",
        "jane_doe",
        "$2a$10$hash",
        PlayerStatus.ACTIVE,
        FIXED_NOW.minusSeconds(3600));
  }
}
