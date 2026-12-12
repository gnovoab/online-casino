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

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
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
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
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
  private SimpleMeterRegistry meterRegistry;
  private RegistrationService registrationService;

  @BeforeEach
  void setUp() {
    txService = mock(RegistrationTransactionService.class);
    gamstopPort = mock(GamstopPort.class);
    identityHashService =
        new IdentityHashService(new IdentityHashProperties("unit-test-pepper", false));
    passwordEncoder = new BCryptPasswordEncoder(4);
    meterRegistry = new SimpleMeterRegistry();
    Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    registrationService =
        new RegistrationService(
            txService, gamstopPort, identityHashService, passwordEncoder, clock, meterRegistry);
  }

  @AfterEach
  void tearDown() {
    MDC.clear();
  }

  @Test
  @DisplayName(
      "AC-REG-1: registers 18+ non-excluded player, normalizes fields, and hashes password")
  void registerValidApplicantSucceeds() {
    MDC.put(CorrelationIdFilter.MDC_KEY, "corr-123");
    RegisterPlayerRequest request =
        new RegisterPlayerRequest(
            "  Jane ",
            " Doe  ",
            LocalDate.of(1992, 5, 14),
            "  10 Downing Street  ",
            "  London  ",
            "  sw1a 2aa  ",
            "gb",
            "  Player1@Example.COM ",
            "  lucky_player  ",
            "StrongPass123!");
    UUID expectedId = UUID.randomUUID();
    when(txService.existsByEmailOrUsername("player1@example.com", "lucky_player"))
        .thenReturn(false);
    when(txService.hasActiveInternalSelfExclusion(eq("player1@example.com"), any()))
        .thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), eq("corr-123"), eq(ComplianceOutcome.NOT_EXCLUDED)))
        .thenAnswer(invocation -> {
          RegistrationTransactionService.RegistrationDetails details = invocation.getArgument(0);
          return new RegistrationTransactionService.RegistrationCommit.Created(
              new Player(
                  expectedId,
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

    assertThat(response.playerId()).isEqualTo(expectedId);
    assertThat(response.email()).isEqualTo("player1@example.com");
    assertThat(response.username()).isEqualTo("lucky_player");
    assertThat(response.firstName()).isEqualTo("Jane");
    assertThat(response.lastName()).isEqualTo("Doe");
    assertThat(response.status()).isEqualTo(PlayerStatus.ACTIVE);
    assertThat(response.createdAt()).isEqualTo(FIXED_NOW);
    assertThat(meterRegistry.counter("auth.register.total", "outcome", "success").count())
        .isEqualTo(1.0);

    ArgumentCaptor<GamstopCheckRequest> gamstopCaptor =
        ArgumentCaptor.forClass(GamstopCheckRequest.class);
    verify(gamstopPort).check(gamstopCaptor.capture());
    assertThat(gamstopCaptor.getValue())
        .isEqualTo(
            new GamstopCheckRequest(
                "Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", "player1@example.com"));

    ArgumentCaptor<RegistrationTransactionService.RegistrationDetails> detailsCaptor =
        ArgumentCaptor.forClass(RegistrationTransactionService.RegistrationDetails.class);
    verify(txService)
        .commitRegistration(
            detailsCaptor.capture(), eq("corr-123"), eq(ComplianceOutcome.NOT_EXCLUDED));
    RegistrationTransactionService.RegistrationDetails captured = detailsCaptor.getValue();
    assertThat(captured.firstName()).isEqualTo("Jane");
    assertThat(captured.lastName()).isEqualTo("Doe");
    assertThat(captured.dateOfBirth()).isEqualTo(LocalDate.of(1992, 5, 14));
    assertThat(captured.addressLine1()).isEqualTo("10 Downing Street");
    assertThat(captured.city()).isEqualTo("London");
    assertThat(captured.postcode()).isEqualTo("SW1A 2AA");
    assertThat(captured.country()).isEqualTo("GB");
    assertThat(captured.emailNormalized()).isEqualTo("player1@example.com");
    assertThat(captured.username()).isEqualTo("lucky_player");
    assertThat(captured.identityHash())
        .isEqualTo(
            identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA"));
    assertThat(passwordEncoder.matches("StrongPass123!", captured.passwordHash())).isTrue();
  }

  @Test
  @DisplayName("generates fallback UUID correlationId when MDC value is blank")
  void registerGeneratesCorrelationIdWhenMdcIsBlank() {
    MDC.put(CorrelationIdFilter.MDC_KEY, "   ");
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "blank-mdc@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), any(), eq(ComplianceOutcome.NOT_EXCLUDED)))
        .thenReturn(
            new RegistrationTransactionService.RegistrationCommit.Created(
                persistedPlayer("blank-mdc@example.com")));

    registrationService.register(request);

    ArgumentCaptor<String> corrCaptor = ArgumentCaptor.forClass(String.class);
    verify(txService)
        .commitRegistration(any(), corrCaptor.capture(), eq(ComplianceOutcome.NOT_EXCLUDED));
    assertThat(corrCaptor.getValue()).isNotBlank();
    assertThat(UUID.fromString(corrCaptor.getValue())).isNotNull();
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
    assertThat(meterRegistry.counter("auth.register.total", "outcome", "success").count())
        .isEqualTo(1.0);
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

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "underage").count())
        .isEqualTo(1.0);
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

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "conflict").count())
        .isEqualTo(1.0);
    verifyNoInteractions(gamstopPort);
  }

  @Test
  @DisplayName("AC-REG-4b: maps DuplicateKeyException to 409 Conflict")
  void registerDuplicateKeyExceptionMapsTo409() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "race@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitRegistration(any(), any(), any()))
        .thenThrow(new DuplicateKeyException("duplicate key"));

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("PLAYER_ALREADY_EXISTS");
        });

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "conflict").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("AC-REG-4b: maps PostgreSQL SQLState 23505 DataIntegrityViolationException to 409")
  void registerPostgresUniqueViolationMapsTo409() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "pg-race@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    SQLException pgUnique = new SQLException("duplicate key value violates unique", "23505");
    when(txService.commitRegistration(any(), any(), any()))
        .thenThrow(
            new DataIntegrityViolationException("constraint", new RuntimeException(pgUnique)));

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("PLAYER_ALREADY_EXISTS");
        });

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "conflict").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("rethrows non-unique DataIntegrityViolationException without mapping to 409")
  void registerNonUniqueDataIntegrityViolationIsRethrown() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "non-unique@example.com");
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    SQLException notNullViolation = new SQLException("null value in column", "23502");
    DataIntegrityViolationException dive =
        new DataIntegrityViolationException("not null", notNullViolation);
    when(txService.commitRegistration(any(), any(), any())).thenThrow(dive);

    assertThatThrownBy(() -> registrationService.register(request)).isSameAs(dive);
    assertThat(meterRegistry.counter("auth.register.total", "outcome", "conflict").count())
        .isZero();
  }

  @Test
  @DisplayName("AC-REG-5: blocks internally self-excluded applicant with 403 and records audit")
  void registerInternallySelfExcludedThrows403() {
    MDC.put(CorrelationIdFilter.MDC_KEY, "corr-se");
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

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "self_excluded").count())
        .isEqualTo(1.0);
    verify(txService)
        .recordRejectedComplianceAudit(
            eq("corr-se"),
            eq(ComplianceCheckType.INTERNAL_SELF_EXCLUSION),
            eq(ComplianceOutcome.EXCLUDED));
    verifyNoInteractions(gamstopPort);
  }

  @Test
  @DisplayName("AC-REG-6: blocks GAMSTOP EXCLUDED applicant with 403 and records audit")
  void registerGamstopExcludedThrows403() {
    MDC.put(CorrelationIdFilter.MDC_KEY, "corr-gs-excl");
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

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "gamstop_excluded").count())
        .isEqualTo(1.0);
    verify(txService)
        .recordRejectedComplianceAudit(
            eq("corr-gs-excl"), eq(ComplianceCheckType.GAMSTOP), eq(ComplianceOutcome.EXCLUDED));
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
    assertThat(meterRegistry.counter("auth.register.total", "outcome", "success").count())
        .isEqualTo(1.0);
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

    assertThat(
            meterRegistry
                .counter("auth.register.total", "outcome", "compliance_unavailable")
                .count())
        .isEqualTo(1.0);
    verify(txService)
        .recordRejectedComplianceAudit(
            any(), eq(ComplianceCheckType.GAMSTOP), eq(ComplianceOutcome.UNAVAILABLE));
    verify(txService, never()).commitRegistration(any(), any(), any());
  }

  @Test
  @DisplayName("AC-REG-8: fails closed with 503 when GAMSTOP returns null")
  void registerGamstopReturnsNullFailsClosedWith503() {
    RegisterPlayerRequest request =
        requestWith("Jane", "Doe", LocalDate.of(1992, 5, 14), "null-gs@example.com");
    when(gamstopPort.check(any())).thenReturn(null);

    assertThatThrownBy(() -> registrationService.register(request))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(ce.getErrorCode()).isEqualTo("COMPLIANCE_CHECK_UNAVAILABLE");
        });

    assertThat(
            meterRegistry
                .counter("auth.register.total", "outcome", "compliance_unavailable")
                .count())
        .isEqualTo(1.0);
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

    assertThat(
            meterRegistry
                .counter("auth.register.total", "outcome", "compliance_unavailable")
                .count())
        .isEqualTo(1.0);
    verify(txService)
        .recordRejectedComplianceAudit(
            any(), eq(ComplianceCheckType.GAMSTOP), eq(ComplianceOutcome.UNAVAILABLE));
    verify(txService, never()).commitRegistration(any(), any(), any());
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

    assertThat(meterRegistry.counter("auth.register.total", "outcome", "self_excluded").count())
        .isEqualTo(1.0);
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
