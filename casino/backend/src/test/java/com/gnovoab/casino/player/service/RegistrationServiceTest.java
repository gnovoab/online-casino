package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashProperties;
import com.gnovoab.casino.shared.security.IdentityHashService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@DisplayName("RegistrationService Unit Tests")
class RegistrationServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

  private RegistrationTransactionService txService;
  private GamstopPort gamstopPort;
  private IdentityHashService identityHashService;
  private PasswordEncoder passwordEncoder;
  private RegistrationService registrationService;

  @BeforeEach
  void setUp() {
    txService = mock(RegistrationTransactionService.class);
    gamstopPort = mock(GamstopPort.class);
    identityHashService =
        new IdentityHashService(new IdentityHashProperties("unit-test-pepper", false));
    passwordEncoder = new BCryptPasswordEncoder(4);
    Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    registrationService =
        new RegistrationService(
            txService,
            gamstopPort,
            identityHashService,
            passwordEncoder,
            clock,
            new SimpleMeterRegistry());
  }

  @Test
  @DisplayName(
      "AC-REG-1: registers 18+ non-excluded player, normalizes fields, and hashes password")
  void registerValidApplicantSucceeds() {
    RegisterPlayerRequest request =
        requestWith("  Jane ", " Doe  ", LocalDate.of(1992, 5, 14), "  Player1@Example.COM ");
    when(txService.existsByEmailOrUsername("player1@example.com", "lucky_player"))
        .thenReturn(false);
    when(txService.hasActiveInternalSelfExclusion(eq("player1@example.com"), any()))
        .thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), any(), eq(ComplianceOutcome.NOT_EXCLUDED)))
        .thenAnswer(invocation -> {
          RegistrationTransactionService.RegistrationDetails details = invocation.getArgument(0);
          return new RegistrationTransactionService.RegistrationCommit.Created(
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
                  FIXED_NOW));
        });

    PlayerProfileResponse response = registrationService.register(request);

    assertThat(response.email()).isEqualTo("player1@example.com");
    assertThat(response.username()).isEqualTo("lucky_player");
    assertThat(response.firstName()).isEqualTo("Jane");
    assertThat(response.lastName()).isEqualTo("Doe");
    assertThat(response.status()).isEqualTo(PlayerStatus.ACTIVE);
    assertThat(response.createdAt()).isEqualTo(FIXED_NOW);

    ArgumentCaptor<RegistrationTransactionService.RegistrationDetails> detailsCaptor =
        ArgumentCaptor.forClass(RegistrationTransactionService.RegistrationDetails.class);
    verify(txService)
        .commitRegistration(detailsCaptor.capture(), any(), eq(ComplianceOutcome.NOT_EXCLUDED));
    assertThat(detailsCaptor.getValue().postcode()).isEqualTo("SW1A 2AA");
    assertThat(passwordEncoder.matches("StrongPass123!", detailsCaptor.getValue().passwordHash()))
        .isTrue();
  }

  @Test
  @DisplayName("AC-REG-2: accepts applicant whose 18th birthday is exactly today (UTC)")
  void registerExactEighteenthBirthdaySucceeds() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(2008, 12, 11), "eighteen@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), any(), eq(ComplianceOutcome.NOT_EXCLUDED)))
        .thenReturn(
            new RegistrationTransactionService.RegistrationCommit.Created(
                persistedPlayer("eighteen@example.com")));

    PlayerProfileResponse response = registrationService.register(request);

    assertThat(response.status()).isEqualTo(PlayerStatus.ACTIVE);
  }

  @Test
  @DisplayName("AC-REG-3: rejects applicant aged 17y 364d with 422 without calling GAMSTOP or DB")
  void registerUnderageApplicantThrows422AndSkipsGamstop() {
    RegisterPlayerRequest request =
        requestWith("Young", "Applicant", LocalDate.of(2008, 12, 12), "young@example.com");

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
          assertThat(ce.getErrorCode()).isEqualTo("UNDERAGE_APPLICANT");
        });

    verifyNoInteractions(gamstopPort);
    verifyNoInteractions(txService);
  }

  @Test
  @DisplayName("AC-REG-4: rejects duplicate email or username with 409 without calling GAMSTOP")
  void registerDuplicateEmailOrUsernameThrows409() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "dup@example.com");
    when(txService.existsByEmailOrUsername("dup@example.com", "lucky_player")).thenReturn(true);

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("PLAYER_ALREADY_EXISTS");
        });

    verifyNoInteractions(gamstopPort);
  }

  @Test
  @DisplayName("AC-REG-4b: maps concurrent DB unique constraint violation to 409 Conflict")
  void registerConcurrentUniqueViolationMapsTo409() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "race@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), any(), any()))
        .thenThrow(new DataIntegrityViolationException("duplicate key"));

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("PLAYER_ALREADY_EXISTS");
        });
  }

  @Test
  @DisplayName("AC-REG-5: blocks internally self-excluded applicant with 403 and records audit")
  void registerInternallySelfExcludedThrows403() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "se@example.com");
    when(txService.hasActiveInternalSelfExclusion(eq("se@example.com"), any())).thenReturn(true);

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
        });

    verify(txService)
        .recordRejectedComplianceAudit(
            any(), eq(ComplianceCheckType.INTERNAL_SELF_EXCLUSION), eq(ComplianceOutcome.EXCLUDED));
    verifyNoInteractions(gamstopPort);
  }

  @Test
  @DisplayName("AC-REG-6: blocks GAMSTOP EXCLUDED applicant with 403 and records audit")
  void registerGamstopExcludedThrows403() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "gamstop-excluded@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.EXCLUDED);

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAMSTOP_EXCLUDED");
        });

    verify(txService)
        .recordRejectedComplianceAudit(
            any(), eq(ComplianceCheckType.GAMSTOP), eq(ComplianceOutcome.EXCLUDED));
    verify(txService, never()).commitRegistration(any(), any(), any());
  }

  @Test
  @DisplayName("AC-REG-7: allows GAMSTOP PREVIOUSLY_EXCLUDED and commits with matching audit")
  void registerGamstopPreviouslyExcludedSucceeds() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "gamstop-previous@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.PREVIOUSLY_EXCLUDED);
    when(txService.commitRegistration(any(), any(), eq(ComplianceOutcome.PREVIOUSLY_EXCLUDED)))
        .thenReturn(
            new RegistrationTransactionService.RegistrationCommit.Created(
                persistedPlayer("gamstop-previous@example.com")));

    PlayerProfileResponse response = registrationService.register(request);

    assertThat(response.status()).isEqualTo(PlayerStatus.ACTIVE);
    verify(txService).commitRegistration(any(), any(), eq(ComplianceOutcome.PREVIOUSLY_EXCLUDED));
  }

  @Test
  @DisplayName("AC-REG-8: fails closed with 503 when GAMSTOP returns UNAVAILABLE")
  void registerGamstopUnavailableThrows503() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "gamstop-unavailable@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.UNAVAILABLE);

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(ce.getErrorCode()).isEqualTo("COMPLIANCE_CHECK_UNAVAILABLE");
        });

    verify(txService)
        .recordRejectedComplianceAudit(
            any(), eq(ComplianceCheckType.GAMSTOP), eq(ComplianceOutcome.UNAVAILABLE));
    verify(txService, never()).commitRegistration(any(), any(), any());
  }

  @Test
  @DisplayName("AC-REG-8: fails closed with 503 when GAMSTOP throws runtime exception")
  void registerGamstopExceptionFailsClosedWith503() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "err@example.com");
    when(gamstopPort.check(any())).thenThrow(new RuntimeException("timeout"));

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(ce.getErrorCode()).isEqualTo("COMPLIANCE_CHECK_UNAVAILABLE");
        });
  }

  @Test
  @DisplayName("rejects with 403 SELF_EXCLUDED if internal self-exclusion committed during GAMSTOP")
  void registerExcludedAtCommitThrows403() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "race-se@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), any(), eq(ComplianceOutcome.NOT_EXCLUDED)))
        .thenReturn(new RegistrationTransactionService.RegistrationCommit.Excluded());

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
        });
  }

  private static RegisterPlayerRequest requestWith(
      String firstName, String lastName, LocalDate dob, String email) {
    return new RegisterPlayerRequest(
        firstName,
        lastName,
        dob,
        "10 Downing Street",
        "London",
        "sw1a 2aa",
        "GB",
        email,
        "lucky_player",
        "StrongPass123!");
  }

  private static Player persistedPlayer(String email) {
    return new Player(
        UUID.randomUUID(),
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        email,
        "lucky_player",
        "hashed-pw",
        PlayerStatus.ACTIVE,
        FIXED_NOW);
  }
}
