package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class RegistrationService {

  private static final Logger LOG = LoggerFactory.getLogger(RegistrationService.class);
  private static final int MINIMUM_AGE_YEARS = 18;

  private final RegistrationTransactionService txService;
  private final GamstopPort gamstopPort;
  private final IdentityHashService identityHashService;
  private final PasswordEncoder passwordEncoder;
  private final Clock clock;
  private final MeterRegistry meterRegistry;

  public RegistrationService(
      RegistrationTransactionService txService,
      GamstopPort gamstopPort,
      IdentityHashService identityHashService,
      PasswordEncoder passwordEncoder,
      Clock clock,
      MeterRegistry meterRegistry) {
    this.txService = txService;
    this.gamstopPort = gamstopPort;
    this.identityHashService = identityHashService;
    this.passwordEncoder = passwordEncoder;
    this.clock = clock;
    this.meterRegistry = meterRegistry;
  }

  public PlayerProfileResponse register(RegisterPlayerRequest request) {
    String firstName = request.firstName().trim();
    String lastName = request.lastName().trim();
    LocalDate dateOfBirth = request.dateOfBirth();
    String addressLine1 = request.addressLine1().trim();
    String city = request.city().trim();
    String postcode = request.postcode().trim().toUpperCase(Locale.ROOT);
    String country = request.country().trim().toUpperCase(Locale.ROOT);
    String emailNormalized = request.email().trim().toLowerCase(Locale.ROOT);
    String username = request.username().trim();

    // Step 1: 18+ age check using UTC date from injected Clock (AC-REG-2, AC-REG-3)
    LocalDate todayUtc = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    if (dateOfBirth.isAfter(todayUtc.minusYears(MINIMUM_AGE_YEARS))) {
      meterRegistry.counter("auth.register.total", "outcome", "underage").increment();
      throw new CasinoException(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "UNDERAGE_APPLICANT",
          "Underage Applicant",
          "Applicant must be at least 18 years old to register.");
    }

    // Step 2: Uniqueness pre-check before external compliance calls (AC-REG-4)
    if (txService.existsByEmailOrUsername(emailNormalized, username)) {
      meterRegistry.counter("auth.register.total", "outcome", "conflict").increment();
      throw playerAlreadyExists();
    }

    String correlationId = currentCorrelationId();
    String identityHash =
        identityHashService.computeHash(firstName, lastName, dateOfBirth, postcode);

    // Step 3: Internal self-exclusion check by normalized email or identity hash (AC-REG-5,
    // AC-SE-4)
    if (txService.hasActiveInternalSelfExclusion(emailNormalized, identityHash)) {
      txService.recordRejectedComplianceAudit(
          correlationId, ComplianceCheckType.INTERNAL_SELF_EXCLUSION, ComplianceOutcome.EXCLUDED);
      meterRegistry.counter("auth.register.total", "outcome", "self_excluded").increment();
      throw selfExcludedAtRegistration();
    }

    // Step 4: External GAMSTOP check outside any DB transaction, fail-closed (AC-REG-6..8)
    GamstopOutcome gamstopOutcome =
        checkGamstopFailClosed(firstName, lastName, dateOfBirth, postcode, emailNormalized);
    ComplianceOutcome gamstopAuditOutcome;
    switch (gamstopOutcome) {
      case NOT_EXCLUDED -> gamstopAuditOutcome = ComplianceOutcome.NOT_EXCLUDED;
      case PREVIOUSLY_EXCLUDED -> gamstopAuditOutcome = ComplianceOutcome.PREVIOUSLY_EXCLUDED;
      case EXCLUDED -> {
        txService.recordRejectedComplianceAudit(
            correlationId, ComplianceCheckType.GAMSTOP, ComplianceOutcome.EXCLUDED);
        meterRegistry.counter("auth.register.total", "outcome", "gamstop_excluded").increment();
        throw new CasinoException(
            HttpStatus.FORBIDDEN,
            "GAMSTOP_EXCLUDED",
            "GAMSTOP Excluded",
            "Registration is blocked due to GAMSTOP self-exclusion.");
      }
      case UNAVAILABLE -> {
        txService.recordRejectedComplianceAudit(
            correlationId, ComplianceCheckType.GAMSTOP, ComplianceOutcome.UNAVAILABLE);
        meterRegistry
            .counter("auth.register.total", "outcome", "compliance_unavailable")
            .increment();
        throw new CasinoException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "COMPLIANCE_CHECK_UNAVAILABLE",
            "Compliance Check Unavailable",
            "Compliance verification is currently unavailable. Please try again later.");
      }
      default -> throw new IllegalStateException("Unexpected GAMSTOP outcome: " + gamstopOutcome);
    }

    // Hash password outside the DB transaction so BCrypt CPU work never holds a connection.
    String passwordHash = Objects.requireNonNull(passwordEncoder.encode(request.password()));

    RegistrationTransactionService.RegistrationDetails details =
        new RegistrationTransactionService.RegistrationDetails(
            firstName,
            lastName,
            dateOfBirth,
            addressLine1,
            city,
            postcode,
            country,
            emailNormalized,
            username,
            passwordHash,
            identityHash);

    // Step 5: Atomic player + wallet + compliance audit commit (AC-REG-1, AC-REG-4b)
    RegistrationTransactionService.RegistrationCommit commit;
    try {
      commit = txService.commitRegistration(details, correlationId, gamstopAuditOutcome);
    } catch (DataIntegrityViolationException ex) {
      if (isUniqueConstraintViolation(ex)) {
        meterRegistry.counter("auth.register.total", "outcome", "conflict").increment();
        throw playerAlreadyExists();
      }
      throw ex;
    }

    if (commit instanceof RegistrationTransactionService.RegistrationCommit.Created created) {
      meterRegistry.counter("auth.register.total", "outcome", "success").increment();
      LOG.info("Player registered successfully: playerId={}", created.player().getId());
      return PlayerProfileResponse.fromPlayer(created.player());
    }

    meterRegistry.counter("auth.register.total", "outcome", "self_excluded").increment();
    throw selfExcludedAtRegistration();
  }

  private GamstopOutcome checkGamstopFailClosed(
      String firstName,
      String lastName,
      LocalDate dateOfBirth,
      String postcode,
      String emailNormalized) {
    try {
      GamstopOutcome outcome =
          gamstopPort.check(
              new GamstopCheckRequest(firstName, lastName, dateOfBirth, postcode, emailNormalized));
      return outcome != null ? outcome : GamstopOutcome.UNAVAILABLE;
    } catch (RuntimeException ex) {
      LOG.warn("GAMSTOP check threw exception; failing closed: {}", ex.getClass().getSimpleName());
      return GamstopOutcome.UNAVAILABLE;
    }
  }

  private static boolean isUniqueConstraintViolation(DataIntegrityViolationException ex) {
    if (ex instanceof DuplicateKeyException) {
      return true;
    }
    Throwable cause = ex.getCause();
    while (cause != null) {
      if (cause instanceof SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }

  private static String currentCorrelationId() {
    String mdcValue = MDC.get(CorrelationIdFilter.MDC_KEY);
    return (mdcValue != null && !mdcValue.isBlank()) ? mdcValue : UUID.randomUUID().toString();
  }

  private static CasinoException playerAlreadyExists() {
    return new CasinoException(
        HttpStatus.CONFLICT,
        "PLAYER_ALREADY_EXISTS",
        "Player Already Exists",
        "An account with the provided email or username already exists.");
  }

  private static CasinoException selfExcludedAtRegistration() {
    return new CasinoException(
        HttpStatus.FORBIDDEN,
        "SELF_EXCLUDED",
        "Self-Excluded",
        "Registration is blocked due to active internal self-exclusion.");
  }
}
