package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.ComplianceAuditLog;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.IdentityHashService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AuthTransactionService Unit Tests")
class AuthTransactionServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

  private PlayerRepository playerRepository;
  private RefreshTokenRepository refreshTokenRepository;
  private SelfExclusionRepository selfExclusionRepository;
  private ComplianceAuditLogRepository complianceAuditLogRepository;
  private IdentityHashService identityHashService;
  private AuthTransactionService txService;

  @BeforeEach
  void setUp() {
    playerRepository = mock(PlayerRepository.class);
    refreshTokenRepository = mock(RefreshTokenRepository.class);
    selfExclusionRepository = mock(SelfExclusionRepository.class);
    complianceAuditLogRepository = mock(ComplianceAuditLogRepository.class);
    identityHashService = mock(IdentityHashService.class);
    when(identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA"))
        .thenReturn("id-hash");
    Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    txService =
        new AuthTransactionService(
            playerRepository,
            refreshTokenRepository,
            selfExclusionRepository,
            complianceAuditLogRepository,
            identityHashService,
            clock);
  }

  @Test
  @DisplayName("clearFailedLogins resets attempts and lockedUntil when non-zero")
  void clearFailedLoginsResetsWhenNonZero() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    player.setFailedLoginAttempts(3);
    player.setLockedUntil(FIXED_NOW.minusSeconds(10));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));

    txService.clearFailedLogins(player.getId());

    assertThat(player.getFailedLoginAttempts()).isZero();
    assertThat(player.getLockedUntil()).isNull();
    verify(playerRepository).save(player);
  }

  @Test
  @DisplayName("reserveLoginAttempt counts an attempt below the threshold without locking")
  void reserveBelowThresholdIncrementsWithoutLock() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    player.setFailedLoginAttempts(2);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));

    var reservation = txService.reserveLoginAttempt(player.getId(), FIXED_NOW);

    assertThat(reservation.allowed()).isTrue();
    assertThat(player.getFailedLoginAttempts()).isEqualTo(3);
    assertThat(player.getLockedUntil()).isNull();
    verify(playerRepository).save(player);
  }

  @Test
  @DisplayName("reserveLoginAttempt allows the 5th attempt and locks for the following attempts")
  void reserveFifthAttemptLocksAccount() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    player.setFailedLoginAttempts(4);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));

    var reservation = txService.reserveLoginAttempt(player.getId(), FIXED_NOW);

    assertThat(reservation.allowed()).isTrue();
    assertThat(player.getFailedLoginAttempts()).isEqualTo(5);
    assertThat(player.getLockedUntil())
        .isEqualTo(FIXED_NOW.plus(AuthTransactionService.LOCKOUT_DURATION));
  }

  @Test
  @DisplayName("reserveLoginAttempt rejects while locked and does not write")
  void reserveWhileLockedRejectsWithoutWrite() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    player.setFailedLoginAttempts(5);
    player.setLockedUntil(FIXED_NOW.plusSeconds(120));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));

    var reservation = txService.reserveLoginAttempt(player.getId(), FIXED_NOW);

    assertThat(reservation.allowed()).isFalse();
    assertThat(reservation.lockedUntil()).isEqualTo(FIXED_NOW.plusSeconds(120));
    assertThat(player.getFailedLoginAttempts()).isEqualTo(5);
    verify(playerRepository, never()).save(any());
  }

  @Test
  @DisplayName("reserveLoginAttempt starts a fresh window once the lock has expired")
  void reserveAfterLockExpiryStartsFreshWindow() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    player.setFailedLoginAttempts(5);
    player.setLockedUntil(FIXED_NOW.minusSeconds(1));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));

    var reservation = txService.reserveLoginAttempt(player.getId(), FIXED_NOW);

    assertThat(reservation.allowed()).isTrue();
    assertThat(player.getFailedLoginAttempts()).isEqualTo(1);
    assertThat(player.getLockedUntil()).isNull();
  }

  @Test
  @DisplayName(
      "hasActiveInternalSelfExclusion delegates playerId, lowercase email, and identityHash")
  void hasActiveInternalSelfExclusionDelegatesWithIdentityHash() {
    UUID playerId = UUID.randomUUID();
    when(selfExclusionRepository.existsActiveForPlayer(
            playerId, "player@example.com", "id-hash-1", FIXED_NOW))
        .thenReturn(true);
    when(selfExclusionRepository.existsActiveForPlayer(
            playerId, "player@example.com", "id-hash-2", FIXED_NOW))
        .thenReturn(false);

    assertThat(
            txService.hasActiveInternalSelfExclusion(playerId, "PLAYER@Example.com", "id-hash-1"))
        .isTrue();
    assertThat(
            txService.hasActiveInternalSelfExclusion(playerId, "PLAYER@Example.com", "id-hash-2"))
        .isFalse();
  }

  @Test
  @DisplayName("commitLogin issues a session and records the previous last login")
  void commitLoginIssuesSession() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    Instant previous = FIXED_NOW.minusSeconds(3600);
    player.setLastLoginAt(previous);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(selfExclusionRepository.existsActiveForPlayer(
            player.getId(), "player@example.com", "id-hash", FIXED_NOW))
        .thenReturn(false);

    var commit =
        txService.commitLogin(
            player.getId(), "id-hash", "hash", UUID.randomUUID(), FIXED_NOW.plusSeconds(60), false);

    assertThat(commit).isEqualTo(new AuthTransactionService.LoginCommit.Issued(previous));
    assertThat(player.getLastLoginAt()).isEqualTo(FIXED_NOW);
    verify(refreshTokenRepository).save(any(RefreshToken.class));
  }

  @Test
  @DisplayName(
      "commitLogin refuses a SELF_EXCLUDED player when a covering record still exists"
          + " (unexpired or PERMANENT)")
  void commitLoginSelfExcludedWithCoveringRecordIssuesNothing() {
    Player player = samplePlayer(PlayerStatus.SELF_EXCLUDED);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(selfExclusionRepository.existsActiveForPlayer(
            player.getId(), "player@example.com", "id-hash", FIXED_NOW))
        .thenReturn(true);

    var commit =
        txService.commitLogin(
            player.getId(), "id-hash", "hash", UUID.randomUUID(), FIXED_NOW.plusSeconds(60), true);

    assertThat(commit).isInstanceOf(AuthTransactionService.LoginCommit.Excluded.class);
    assertThat(player.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);
    verify(selfExclusionRepository, never()).expireActiveByPlayerId(any(), any());
    verify(refreshTokenRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "BR-SE-3: commitLogin reactivates a SELF_EXCLUDED player with no covering record: expires"
          + " the player's expired records, flips status to ACTIVE, and issues the session")
  void commitLoginSelfExcludedWithoutCoveringRecordReactivatesAndIssues() {
    Player player = samplePlayer(PlayerStatus.SELF_EXCLUDED);
    Instant previous = FIXED_NOW.minusSeconds(7200);
    player.setLastLoginAt(previous);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(selfExclusionRepository.existsActiveForPlayer(
            player.getId(), "player@example.com", "id-hash", FIXED_NOW))
        .thenReturn(false);
    when(selfExclusionRepository.expireActiveByPlayerId(player.getId(), FIXED_NOW)).thenReturn(1);

    var commit =
        txService.commitLogin(
            player.getId(), "id-hash", "hash", UUID.randomUUID(), FIXED_NOW.plusSeconds(60), true);

    assertThat(commit).isEqualTo(new AuthTransactionService.LoginCommit.Issued(previous));
    assertThat(player.getStatus()).isEqualTo(PlayerStatus.ACTIVE);
    assertThat(player.getLastLoginAt()).isEqualTo(FIXED_NOW);
    verify(selfExclusionRepository).expireActiveByPlayerId(player.getId(), FIXED_NOW);
    verify(refreshTokenRepository).save(any(RefreshToken.class));
  }

  @Test
  @DisplayName(
      "C4/BR-SE-3: commitLogin does not reactivate a player who was ACTIVE at pre-check but"
          + " flipped to SELF_EXCLUDED during the GAMSTOP call (candidate=false)")
  void commitLoginFlipDuringGamstopIsNotReactivated() {
    Player player = samplePlayer(PlayerStatus.SELF_EXCLUDED);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(selfExclusionRepository.existsActiveForPlayer(
            player.getId(), "player@example.com", "id-hash", FIXED_NOW))
        .thenReturn(false);

    var commit =
        txService.commitLogin(
            player.getId(), "id-hash", "hash", UUID.randomUUID(), FIXED_NOW.plusSeconds(60), false);

    assertThat(commit).isInstanceOf(AuthTransactionService.LoginCommit.Excluded.class);
    assertThat(player.getStatus()).isEqualTo(PlayerStatus.SELF_EXCLUDED);
    verify(selfExclusionRepository, never()).expireActiveByPlayerId(any(), any());
    verify(refreshTokenRepository, never()).save(any());
  }

  @Test
  @DisplayName("commitLogin refuses when an active internal self-exclusion exists")
  void commitLoginActiveSelfExclusionIssuesNothing() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(selfExclusionRepository.existsActiveForPlayer(
            player.getId(), "player@example.com", "id-hash", FIXED_NOW))
        .thenReturn(true);

    var commit =
        txService.commitLogin(
            player.getId(), "id-hash", "hash", UUID.randomUUID(), FIXED_NOW.plusSeconds(60), false);

    assertThat(commit).isInstanceOf(AuthTransactionService.LoginCommit.Excluded.class);
    verify(refreshTokenRepository, never()).save(any());
  }

  @Test
  @DisplayName("rotateRefreshToken returns Invalid when token is unknown")
  void rotateRefreshTokenUnknownReturnsInvalid() {
    when(refreshTokenRepository.findPlayerIdByTokenHash("missing")).thenReturn(Optional.empty());

    var result = txService.rotateRefreshToken("missing", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result).isInstanceOf(AuthTransactionService.RefreshRotationResult.Invalid.class);
  }

  @Test
  @DisplayName("rotateRefreshToken rotates a valid token and revokes the old one")
  void rotateRefreshTokenValidRotates() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    RefreshToken valid = refreshToken(player.getId(), "valid-hash", FIXED_NOW.plusSeconds(3600));
    when(refreshTokenRepository.findPlayerIdByTokenHash("valid-hash"))
        .thenReturn(Optional.of(player.getId()));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(refreshTokenRepository.findByTokenHash("valid-hash")).thenReturn(Optional.of(valid));

    var result =
        txService.rotateRefreshToken("valid-hash", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result).isInstanceOf(AuthTransactionService.RefreshRotationResult.Rotated.class);
    assertThat(valid.isRevoked()).isTrue();
    verify(refreshTokenRepository, org.mockito.Mockito.times(2)).save(any(RefreshToken.class));
  }

  @Test
  @DisplayName("rotateRefreshToken detects reuse of a revoked token and revokes all sessions")
  void rotateRefreshTokenReuseRevokesAll() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    RefreshToken revoked = refreshToken(player.getId(), "reused-hash", FIXED_NOW.plusSeconds(3600));
    revoked.setRevokedAt(FIXED_NOW.minusSeconds(5));
    when(refreshTokenRepository.findPlayerIdByTokenHash("reused-hash"))
        .thenReturn(Optional.of(player.getId()));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(refreshTokenRepository.findByTokenHash("reused-hash")).thenReturn(Optional.of(revoked));

    var result =
        txService.rotateRefreshToken("reused-hash", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result)
        .isEqualTo(new AuthTransactionService.RefreshRotationResult.ReuseDetected(player.getId()));
    verify(refreshTokenRepository).revokeAllActiveByPlayerId(player.getId(), FIXED_NOW);
  }

  @Test
  @DisplayName("rotateRefreshToken returns Invalid when token is expired")
  void rotateRefreshTokenExpiredReturnsInvalid() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    RefreshToken expired = refreshToken(player.getId(), "expired-hash", FIXED_NOW.minusSeconds(1));
    when(refreshTokenRepository.findPlayerIdByTokenHash("expired-hash"))
        .thenReturn(Optional.of(player.getId()));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(refreshTokenRepository.findByTokenHash("expired-hash")).thenReturn(Optional.of(expired));

    var result =
        txService.rotateRefreshToken("expired-hash", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result).isInstanceOf(AuthTransactionService.RefreshRotationResult.Invalid.class);
  }

  @Test
  @DisplayName("rotateRefreshToken returns PlayerExcluded when player is SELF_EXCLUDED")
  void rotateRefreshTokenExcludedPlayerReturnsPlayerExcluded() {
    Player player = samplePlayer(PlayerStatus.SELF_EXCLUDED);
    RefreshToken valid = refreshToken(player.getId(), "valid-hash", FIXED_NOW.plusSeconds(3600));
    when(refreshTokenRepository.findPlayerIdByTokenHash("valid-hash"))
        .thenReturn(Optional.of(player.getId()));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(refreshTokenRepository.findByTokenHash("valid-hash")).thenReturn(Optional.of(valid));

    var result =
        txService.rotateRefreshToken("valid-hash", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result)
        .isInstanceOf(AuthTransactionService.RefreshRotationResult.PlayerExcluded.class);
    verify(refreshTokenRepository).revokeAllActiveByPlayerId(player.getId(), FIXED_NOW);
  }

  @Test
  @DisplayName(
      "rotateRefreshToken returns PlayerExcluded and revokes all active sessions when an active"
          + " self-exclusion matches identity_hash for an ACTIVE player")
  void rotateRefreshTokenActiveIdentityHashSelfExclusionReturnsPlayerExcluded() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    RefreshToken valid = refreshToken(player.getId(), "valid-hash", FIXED_NOW.plusSeconds(3600));
    when(refreshTokenRepository.findPlayerIdByTokenHash("valid-hash"))
        .thenReturn(Optional.of(player.getId()));
    when(playerRepository.findByIdForUpdate(player.getId())).thenReturn(Optional.of(player));
    when(refreshTokenRepository.findByTokenHash("valid-hash")).thenReturn(Optional.of(valid));
    when(selfExclusionRepository.existsActiveForPlayer(
            player.getId(), "player@example.com", "id-hash", FIXED_NOW))
        .thenReturn(true);

    var result =
        txService.rotateRefreshToken("valid-hash", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result)
        .isInstanceOf(AuthTransactionService.RefreshRotationResult.PlayerExcluded.class);
    verify(refreshTokenRepository).revokeAllActiveByPlayerId(player.getId(), FIXED_NOW);
    verify(refreshTokenRepository, never()).save(any());
  }

  @Test
  @DisplayName("rotateRefreshToken returns Invalid when player no longer exists")
  void rotateRefreshTokenMissingPlayerReturnsInvalid() {
    UUID playerId = UUID.randomUUID();
    when(refreshTokenRepository.findPlayerIdByTokenHash("orphan-hash"))
        .thenReturn(Optional.of(playerId));
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.empty());

    var result =
        txService.rotateRefreshToken("orphan-hash", "new-hash", FIXED_NOW.plusSeconds(3600));

    assertThat(result).isInstanceOf(AuthTransactionService.RefreshRotationResult.Invalid.class);
  }

  @Test
  @DisplayName(
      "AC-LOG-8: revokeRefreshToken locks owner, revokes active token, and is idempotent when"
          + " unknown or already revoked")
  void revokeRefreshTokenRevokesActiveAndIsIdempotentWhenUnknownOrRevoked() {
    UUID ownerId = UUID.randomUUID();
    RefreshToken token = refreshToken(ownerId, "tok-hash", FIXED_NOW.plusSeconds(3600));
    when(refreshTokenRepository.findPlayerIdByTokenHash("unknown-hash"))
        .thenReturn(Optional.empty());
    when(refreshTokenRepository.findPlayerIdByTokenHash("tok-hash"))
        .thenReturn(Optional.of(ownerId));
    when(refreshTokenRepository.findByTokenHash("tok-hash")).thenReturn(Optional.of(token));

    txService.revokeRefreshToken("unknown-hash");
    verify(refreshTokenRepository, never()).save(any());

    txService.revokeRefreshToken("tok-hash");
    assertThat(token.isRevoked()).isTrue();
    verify(playerRepository).findByIdForUpdate(ownerId);
    verify(refreshTokenRepository).save(token);

    // Calling again on already-revoked token does not save a second time
    txService.revokeRefreshToken("tok-hash");
    verify(refreshTokenRepository, org.mockito.Mockito.times(1)).save(token);
  }

  @Test
  @DisplayName("Domain entities preserve all persisted attributes")
  void domainEntitiesPreserveAttributes() {
    Player player = samplePlayer(PlayerStatus.ACTIVE);
    assertThat(player.getAddressLine1()).isEqualTo("10 Downing Street");
    assertThat(player.getCity()).isEqualTo("London");
    assertThat(player.getCountry()).isEqualTo("GB");
    assertThat(player.getCreatedAt()).isEqualTo(FIXED_NOW);

    RefreshToken rt =
        new RefreshToken(
            UUID.randomUUID(),
            player.getId(),
            "hash",
            UUID.randomUUID(),
            FIXED_NOW.plusSeconds(60),
            FIXED_NOW);
    assertThat(rt.getId()).isNotNull();
    assertThat(rt.getTokenHash()).isEqualTo("hash");
    assertThat(rt.getRevokedAt()).isNull();
    assertThat(rt.getCreatedAt()).isEqualTo(FIXED_NOW);

    SelfExclusion se =
        new SelfExclusion(
            UUID.randomUUID(),
            player.getId(),
            "player@example.com",
            "id-hash",
            "SIX_MONTHS",
            FIXED_NOW,
            FIXED_NOW.plusSeconds(1000),
            true,
            FIXED_NOW);
    assertThat(se.getId()).isNotNull();
    assertThat(se.getPlayerId()).isEqualTo(player.getId());
    assertThat(se.getEmailNormalized()).isEqualTo("player@example.com");
    assertThat(se.getIdentityHash()).isEqualTo("id-hash");
    assertThat(se.getDuration()).isEqualTo("SIX_MONTHS");
    assertThat(se.getStartsAt()).isEqualTo(FIXED_NOW);
    assertThat(se.getExpiresAt()).isEqualTo(FIXED_NOW.plusSeconds(1000));
    assertThat(se.isActive()).isTrue();
    assertThat(se.getCreatedAt()).isEqualTo(FIXED_NOW);

    ComplianceAuditLog audit =
        new ComplianceAuditLog(
            UUID.randomUUID(),
            "corr-1",
            ComplianceCheckType.GAMSTOP,
            ComplianceOutcome.NOT_EXCLUDED,
            player.getId(),
            FIXED_NOW);
    assertThat(audit.getId()).isNotNull();
    assertThat(audit.getCorrelationId()).isEqualTo("corr-1");
    assertThat(audit.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
    assertThat(audit.getOutcome()).isEqualTo(ComplianceOutcome.NOT_EXCLUDED);
    assertThat(audit.getPlayerId()).isEqualTo(player.getId());
    assertThat(audit.getCreatedAt()).isEqualTo(FIXED_NOW);
  }

  private static RefreshToken refreshToken(UUID playerId, String hash, Instant expiresAt) {
    return new RefreshToken(
        UUID.randomUUID(),
        playerId,
        hash,
        UUID.randomUUID(),
        expiresAt,
        FIXED_NOW.minusSeconds(100));
  }

  private static Player samplePlayer(PlayerStatus status) {
    return new Player(
        UUID.randomUUID(),
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        "player@example.com",
        "lucky_player",
        "hashed-pw",
        status,
        FIXED_NOW);
  }
}
