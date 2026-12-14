package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.domain.SelfExclusionRequest;
import com.gnovoab.casino.player.domain.SelfExclusionResponse;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashProperties;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

@DisplayName("SelfExclusionService Unit Tests")
class SelfExclusionServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T10:35:00Z");

  private SelfExclusionTransactionService txService;
  private IdentityHashService identityHashService;
  private PasswordEncoder passwordEncoder;
  private SimpleMeterRegistry meterRegistry;
  private SelfExclusionService service;

  @BeforeEach
  void setUp() {
    txService = mock(SelfExclusionTransactionService.class);
    identityHashService =
        new IdentityHashService(new IdentityHashProperties("test-pepper-secret", false));
    passwordEncoder = mock(PasswordEncoder.class);
    meterRegistry = new SimpleMeterRegistry();
    service =
        new SelfExclusionService(txService, identityHashService, passwordEncoder, meterRegistry);
  }

  @AfterEach
  void tearDown() {
    MDC.clear();
  }

  @Test
  @DisplayName("AC-SE-1: valid currentPassword activates self-exclusion and returns response")
  void selfExcludeSucceedsWithValidPassword() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    String expectedHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    SelfExclusionResponse expected =
        new SelfExclusionResponse(
            UUID.randomUUID(),
            SelfExclusionDuration.SIX_MONTHS,
            FIXED_NOW,
            Instant.parse("2027-06-11T10:35:00Z"));
    MDC.put(CorrelationIdFilter.MDC_KEY, "corr-abc");

    when(txService.findPlayerById(playerId)).thenReturn(Optional.of(player));
    when(passwordEncoder.matches("StrongPass123!", "$2a$10$hash")).thenReturn(true);
    when(txService.activateSelfExclusion(
            playerId, expectedHash, SelfExclusionDuration.SIX_MONTHS, "corr-abc"))
        .thenReturn(
            new SelfExclusionTransactionService.SelfExclusionActivation.Activated(expected));

    SelfExclusionResponse actual =
        service.selfExclude(
            playerId, new SelfExclusionRequest(SelfExclusionDuration.SIX_MONTHS, "StrongPass123!"));

    assertThat(actual).isEqualTo(expected);
    assertThat(meterRegistry.counter("player.self_exclusion.total", "outcome", "success").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName(
      "AC-SE-3: wrong currentPassword throws 401 INVALID_CREDENTIALS without creating record")
  void selfExcludeWrongPasswordThrows401() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    when(txService.findPlayerById(playerId)).thenReturn(Optional.of(player));
    when(passwordEncoder.matches("WrongPass123!", "$2a$10$hash")).thenReturn(false);

    assertThatThrownBy(() ->
            service.selfExclude(
                playerId,
                new SelfExclusionRequest(SelfExclusionDuration.ONE_YEAR, "WrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_CREDENTIALS");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    verify(txService, never()).activateSelfExclusion(any(), any(), any(), any());
    assertThat(
            meterRegistry
                .counter("player.self_exclusion.total", "outcome", "invalid_credentials")
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("Already SELF_EXCLUDED player is rejected with 403 SELF_EXCLUDED and ClearCookie")
  void selfExcludeAlreadyExcludedPreCheckThrows403() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    when(txService.findPlayerById(playerId)).thenReturn(Optional.of(player));

    assertThatThrownBy(() ->
            service.selfExclude(
                playerId,
                new SelfExclusionRequest(SelfExclusionDuration.PERMANENT, "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });

    verify(passwordEncoder, never()).matches(any(), any());
    verify(txService, never()).activateSelfExclusion(any(), any(), any(), any());
  }

  @Test
  @DisplayName("Concurrent self-exclusion detected under lock throws 403 SELF_EXCLUDED")
  void selfExcludeAlreadyExcludedUnderLockThrows403() {
    UUID playerId = UUID.randomUUID();
    Player player = activePlayer(playerId);
    when(txService.findPlayerById(playerId)).thenReturn(Optional.of(player));
    when(passwordEncoder.matches("StrongPass123!", "$2a$10$hash")).thenReturn(true);
    when(txService.activateSelfExclusion(
            eq(playerId), any(), eq(SelfExclusionDuration.TWO_YEARS), any()))
        .thenReturn(new SelfExclusionTransactionService.SelfExclusionActivation.AlreadyExcluded());

    assertThatThrownBy(() ->
            service.selfExclude(
                playerId,
                new SelfExclusionRequest(SelfExclusionDuration.TWO_YEARS, "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });
  }

  @Test
  @DisplayName("Missing player on pre-check or under lock throws 401 UNAUTHORIZED")
  void selfExcludeMissingPlayerThrows401() {
    UUID missingId = UUID.randomUUID();
    when(txService.findPlayerById(missingId)).thenReturn(Optional.empty());

    assertThatThrownBy(() ->
            service.selfExclude(
                missingId,
                new SelfExclusionRequest(SelfExclusionDuration.SIX_MONTHS, "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    UUID vanishingId = UUID.randomUUID();
    Player player = activePlayer(vanishingId);
    when(txService.findPlayerById(vanishingId)).thenReturn(Optional.of(player));
    when(passwordEncoder.matches("StrongPass123!", "$2a$10$hash")).thenReturn(true);
    when(txService.activateSelfExclusion(
            eq(vanishingId), any(), eq(SelfExclusionDuration.FIVE_YEARS), any()))
        .thenReturn(new SelfExclusionTransactionService.SelfExclusionActivation.PlayerNotFound());

    assertThatThrownBy(() ->
            service.selfExclude(
                vanishingId,
                new SelfExclusionRequest(SelfExclusionDuration.FIVE_YEARS, "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });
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
        "jane@example.com",
        "jane_doe",
        "$2a$10$hash",
        PlayerStatus.ACTIVE,
        FIXED_NOW.minusSeconds(3600));
  }
}
