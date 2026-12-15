package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.AuthTokenResponse;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

  private static final Logger LOG = LoggerFactory.getLogger(AuthService.class);
  private static final String TOKEN_TYPE_BEARER = "Bearer";

  private final AuthTransactionService txService;
  private final GamstopPort gamstopPort;
  private final IdentityHashService identityHashService;
  private final PasswordEncoder passwordEncoder;
  private final JwtService jwtService;
  private final TokenHashService tokenHashService;
  private final Clock clock;
  private final MeterRegistry meterRegistry;
  private final String dummyPasswordHash;

  public AuthService(
      AuthTransactionService txService,
      GamstopPort gamstopPort,
      IdentityHashService identityHashService,
      PasswordEncoder passwordEncoder,
      JwtService jwtService,
      TokenHashService tokenHashService,
      Clock clock,
      MeterRegistry meterRegistry) {
    this.txService = txService;
    this.gamstopPort = gamstopPort;
    this.identityHashService = identityHashService;
    this.passwordEncoder = passwordEncoder;
    this.jwtService = jwtService;
    this.tokenHashService = tokenHashService;
    this.clock = clock;
    this.meterRegistry = meterRegistry;
    this.dummyPasswordHash =
        Objects.requireNonNull(passwordEncoder.encode("timing-parity-dummy-secret-value"));
  }

  public record AuthSessionResult(AuthTokenResponse tokenResponse, String refreshToken) {}

  public AuthSessionResult login(LoginRequest request) {
    String identifier = request.identifier().trim();
    Instant now = clock.instant();

    Optional<Player> playerOpt = txService.findPlayerByIdentifier(identifier);
    if (playerOpt.isEmpty()) {
      // Constant-time parity: execute BCrypt comparison even when account does not exist (AC-LOG-9)
      passwordEncoder.matches(request.password(), dummyPasswordHash);
      meterRegistry.counter("auth.login.total", "outcome", "invalid_credentials").increment();
      throw invalidCredentials();
    }

    Player player = playerOpt.get();

    // Reserve the attempt under the player row lock before any password check (C1).
    AuthTransactionService.AttemptReservation reservation =
        txService.reserveLoginAttempt(player.getId(), now);
    if (!reservation.allowed()) {
      // Same BCrypt cost as the other paths, so a locked account is not timing-distinguishable
      // (H3).
      passwordEncoder.matches(request.password(), dummyPasswordHash);
      meterRegistry.counter("auth.login.total", "outcome", "account_locked").increment();
      Instant lockedUntil =
          Objects.requireNonNull(reservation.lockedUntil(), "locked reservation has lockedUntil");
      long retryAfter = Math.max(1L, Duration.between(now, lockedUntil).toSeconds());
      throw new CasinoException(
          HttpStatus.LOCKED,
          "ACCOUNT_LOCKED",
          "Account Locked",
          "Account is temporarily locked due to repeated failed login attempts.",
          retryAfter);
    }

    if (!passwordEncoder.matches(request.password(), player.getPasswordHash())) {
      // The attempt is already counted by the reservation.
      meterRegistry.counter("auth.login.total", "outcome", "invalid_credentials").increment();
      throw invalidCredentials();
    }

    txService.clearFailedLogins(player.getId());

    String correlationId = currentCorrelationId();
    String identityHash =
        identityHashService.computeHash(
            player.getFirstName(),
            player.getLastName(),
            player.getDateOfBirth(),
            player.getPostcode());
    // BR-SE-3: only a covering internal record (expires_at IS NULL OR expires_at > now) blocks
    // here. A SELF_EXCLUDED player whose records have all expired (expires_at <= now), or whose
    // exclusion is GAMSTOP-origin with no internal record, falls through to the live GAMSTOP
    // check below and is reactivated at commit (commitLogin) iff GAMSTOP passes. PERMANENT
    // records (expires_at IS NULL, BR-SE-4) always cover, so they never reach the GAMSTOP call.
    // Eligibility is pinned to the status observed at this pre-check: a player who was ACTIVE
    // here but is flipped to SELF_EXCLUDED while the GAMSTOP call is in flight must not be
    // reactivated by this login's commit (C4), so the snapshot travels into commitLogin.
    boolean expiryReactivationCandidate = player.getStatus() == PlayerStatus.SELF_EXCLUDED;
    if (txService.hasActiveInternalSelfExclusion(player.getId(), player.getEmail(), identityHash)) {
      txService.recordComplianceAudit(
          correlationId,
          ComplianceCheckType.INTERNAL_SELF_EXCLUSION,
          ComplianceOutcome.EXCLUDED,
          player.getId());
      meterRegistry.counter("auth.login.total", "outcome", "self_excluded").increment();
      throw selfExcluded();
    }

    GamstopOutcome gamstopOutcome = checkGamstopFailClosed(player);
    switch (gamstopOutcome) {
      case NOT_EXCLUDED ->
          txService.recordComplianceAudit(
              correlationId,
              ComplianceCheckType.GAMSTOP,
              ComplianceOutcome.NOT_EXCLUDED,
              player.getId());
      case PREVIOUSLY_EXCLUDED ->
          txService.recordComplianceAudit(
              correlationId,
              ComplianceCheckType.GAMSTOP,
              ComplianceOutcome.PREVIOUSLY_EXCLUDED,
              player.getId());
      case EXCLUDED -> {
        txService.transitionToSelfExcludedAndRevokeTokens(
            player.getId(), correlationId, ComplianceCheckType.GAMSTOP, ComplianceOutcome.EXCLUDED);
        meterRegistry.counter("auth.login.total", "outcome", "gamstop_excluded").increment();
        throw new CasinoException(
            HttpStatus.FORBIDDEN,
            "GAMSTOP_EXCLUDED",
            "GAMSTOP Excluded",
            "Account is blocked due to GAMSTOP self-exclusion.",
            null,
            true);
      }
      case UNAVAILABLE -> {
        txService.recordComplianceAudit(
            correlationId,
            ComplianceCheckType.GAMSTOP,
            ComplianceOutcome.UNAVAILABLE,
            player.getId());
        meterRegistry.counter("auth.login.total", "outcome", "compliance_unavailable").increment();
        throw new CasinoException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "COMPLIANCE_CHECK_UNAVAILABLE",
            "Compliance Check Unavailable",
            "Compliance verification is currently unavailable. Please try again later.");
      }
      default -> throw new IllegalStateException("Unexpected GAMSTOP outcome: " + gamstopOutcome);
    }

    String rawRefreshToken = tokenHashService.generateOpaqueRefreshToken();
    String refreshTokenHash = tokenHashService.sha256Hex(rawRefreshToken);
    Instant refreshExpiresAt = now.plus(Duration.ofDays(jwtService.refreshTokenTtlDays()));

    // Re-checks status and self-exclusion under the player lock (C4).
    AuthTransactionService.LoginCommit commit =
        txService.commitLogin(
            player.getId(),
            identityHash,
            refreshTokenHash,
            UUID.randomUUID(),
            refreshExpiresAt,
            expiryReactivationCandidate);

    if (commit instanceof AuthTransactionService.LoginCommit.Issued issued) {
      String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());
      meterRegistry.counter("auth.login.total", "outcome", "success").increment();
      AuthTokenResponse tokenResponse =
          new AuthTokenResponse(
              accessToken,
              TOKEN_TYPE_BEARER,
              jwtService.accessTokenTtlSeconds(),
              issued.previousLastLoginAt());
      return new AuthSessionResult(tokenResponse, rawRefreshToken);
    }

    // Excluded between the pre-check and commit (e.g. a concurrent self-exclusion). No tokens.
    txService.recordComplianceAudit(
        correlationId,
        ComplianceCheckType.INTERNAL_SELF_EXCLUSION,
        ComplianceOutcome.EXCLUDED,
        player.getId());
    meterRegistry.counter("auth.login.total", "outcome", "self_excluded").increment();
    throw selfExcluded();
  }

  public AuthSessionResult refresh(String rawRefreshToken) {
    Instant now = clock.instant();
    String oldTokenHash = tokenHashService.sha256Hex(rawRefreshToken);
    String newRawRefreshToken = tokenHashService.generateOpaqueRefreshToken();
    String newTokenHash = tokenHashService.sha256Hex(newRawRefreshToken);
    Instant newExpiresAt = now.plus(Duration.ofDays(jwtService.refreshTokenTtlDays()));

    AuthTransactionService.RefreshRotationResult result =
        txService.rotateRefreshToken(oldTokenHash, newTokenHash, newExpiresAt);

    if (result instanceof AuthTransactionService.RefreshRotationResult.Rotated rotated) {
      String accessToken = jwtService.issueAccessToken(rotated.playerId(), rotated.username());
      meterRegistry.counter("auth.refresh.total", "outcome", "success").increment();
      AuthTokenResponse tokenResponse =
          new AuthTokenResponse(
              accessToken,
              TOKEN_TYPE_BEARER,
              jwtService.accessTokenTtlSeconds(),
              rotated.lastLoginAt());
      return new AuthSessionResult(tokenResponse, newRawRefreshToken);
    }

    if (result instanceof AuthTransactionService.RefreshRotationResult.ReuseDetected) {
      LOG.warn("Refresh token reuse detected; all active sessions revoked for player");
      meterRegistry.counter("auth.refresh.total", "outcome", "reuse_detected").increment();
      throw invalidRefreshToken();
    }

    if (result instanceof AuthTransactionService.RefreshRotationResult.PlayerExcluded) {
      meterRegistry.counter("auth.refresh.total", "outcome", "self_excluded").increment();
      throw selfExcluded();
    }

    meterRegistry.counter("auth.refresh.total", "outcome", "invalid").increment();
    throw invalidRefreshToken();
  }

  public void logout(@Nullable String rawRefreshToken) {
    if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
      String tokenHash = tokenHashService.sha256Hex(rawRefreshToken);
      txService.revokeRefreshToken(tokenHash);
    }
    meterRegistry.counter("auth.logout.total", "outcome", "success").increment();
  }

  private GamstopOutcome checkGamstopFailClosed(Player player) {
    try {
      GamstopOutcome outcome =
          gamstopPort.check(
              new GamstopCheckRequest(
                  player.getFirstName(),
                  player.getLastName(),
                  player.getDateOfBirth(),
                  player.getPostcode(),
                  player.getEmail()));
      return outcome != null ? outcome : GamstopOutcome.UNAVAILABLE;
    } catch (RuntimeException ex) {
      LOG.warn("GAMSTOP check threw exception; failing closed: {}", ex.getClass().getSimpleName());
      return GamstopOutcome.UNAVAILABLE;
    }
  }

  private static String currentCorrelationId() {
    String mdcValue = MDC.get(CorrelationIdFilter.MDC_KEY);
    return (mdcValue != null && !mdcValue.isBlank()) ? mdcValue : UUID.randomUUID().toString();
  }

  private static CasinoException invalidCredentials() {
    return new CasinoException(
        HttpStatus.UNAUTHORIZED,
        "INVALID_CREDENTIALS",
        "Invalid Credentials",
        "The provided credentials are invalid.");
  }

  private static CasinoException selfExcluded() {
    return new CasinoException(
        HttpStatus.FORBIDDEN,
        "SELF_EXCLUDED",
        "Self-Excluded",
        "Account is blocked due to active self-exclusion.",
        null,
        true);
  }

  private static CasinoException invalidRefreshToken() {
    return new CasinoException(
        HttpStatus.UNAUTHORIZED,
        "INVALID_REFRESH_TOKEN",
        "Invalid Refresh Token",
        "The provided refresh token is invalid, expired, or revoked.",
        null,
        true);
  }
}
