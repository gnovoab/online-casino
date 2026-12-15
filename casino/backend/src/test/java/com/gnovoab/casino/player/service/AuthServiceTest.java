package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.AuthTokenResponse;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.ComplianceOutcome;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashProperties;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.security.JwtService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@DisplayName("AuthService Unit Tests")
class AuthServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

  private AuthTransactionService txService;
  private GamstopPort gamstopPort;
  private IdentityHashService identityHashService;
  private PasswordEncoder passwordEncoder;
  private JwtService jwtService;
  private TokenHashService tokenHashService;
  private SimpleMeterRegistry meterRegistry;
  private AuthService authService;

  @BeforeEach
  void setUp() {
    txService = mock(AuthTransactionService.class);
    gamstopPort = mock(GamstopPort.class);
    identityHashService =
        new IdentityHashService(new IdentityHashProperties("unit-test-pepper", false));
    passwordEncoder = spy(new BCryptPasswordEncoder(4));
    jwtService = mock(JwtService.class);
    tokenHashService = new TokenHashService();
    meterRegistry = new SimpleMeterRegistry();
    Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    when(jwtService.accessTokenTtlSeconds()).thenReturn(900L);
    when(jwtService.refreshTokenTtlDays()).thenReturn(7L);
    // Defaults: attempts are allowed and commits succeed. Individual tests override these.
    when(txService.reserveLoginAttempt(any(), any()))
        .thenReturn(new AuthTransactionService.AttemptReservation(true, null));
    when(txService.commitLogin(any(), any(), any(), any(), any(), anyBoolean()))
        .thenReturn(new AuthTransactionService.LoginCommit.Issued(null));

    authService =
        new AuthService(
            txService,
            gamstopPort,
            identityHashService,
            passwordEncoder,
            jwtService,
            tokenHashService,
            clock,
            meterRegistry);
  }

  @Test
  @DisplayName("login succeeds for ACTIVE player when GAMSTOP returns NOT_EXCLUDED")
  void loginValidCredentialsNotExcludedReturnsTokens() {
    Player player = activePlayer("player1@example.com", "lucky_player", "StrongPass123!");
    Instant previousLogin = FIXED_NOW.minusSeconds(3600);
    String expectedIdHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    when(txService.findPlayerByIdentifier("lucky_player")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(
            player.getId(), player.getEmail(), expectedIdHash))
        .thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitLogin(
            eq(player.getId()), eq(expectedIdHash), any(), any(), any(), anyBoolean()))
        .thenReturn(new AuthTransactionService.LoginCommit.Issued(previousLogin));
    when(jwtService.issueAccessToken(player.getId(), "lucky_player")).thenReturn("jwt-token");

    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("  lucky_player  ", "StrongPass123!"));
    AuthTokenResponse response = session.tokenResponse();

    assertThat(response.accessToken()).isEqualTo("jwt-token");
    assertThat(response.tokenType()).isEqualTo("Bearer");
    assertThat(response.expiresInSeconds()).isEqualTo(900L);
    assertThat(session.refreshToken()).startsWith("rt_");
    assertThat(response.lastLoginAt()).isEqualTo(previousLogin);
    assertThat(meterRegistry.counter("auth.login.total", "outcome", "success").count())
        .isEqualTo(1.0);
    verify(txService).clearFailedLogins(player.getId());
    verify(txService)
        .recordComplianceAudit(
            any(),
            eq(ComplianceCheckType.GAMSTOP),
            eq(ComplianceOutcome.NOT_EXCLUDED),
            eq(player.getId()));
  }

  @Test
  @DisplayName("login succeeds when GAMSTOP returns PREVIOUSLY_EXCLUDED")
  void loginGamstopPreviouslyExcludedSucceeds() {
    Player player = activePlayer("prev@example.com", "prev_player", "StrongPass123!");
    when(txService.findPlayerByIdentifier("prev@example.com")).thenReturn(Optional.of(player));
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.PREVIOUSLY_EXCLUDED);
    when(jwtService.issueAccessToken(player.getId(), "prev_player")).thenReturn("jwt-prev");

    AuthTokenResponse response =
        authService.login(new LoginRequest("prev@example.com", "StrongPass123!")).tokenResponse();

    assertThat(response.accessToken()).isEqualTo("jwt-prev");
    assertThat(meterRegistry.counter("auth.login.total", "outcome", "success").count())
        .isEqualTo(1.0);
    verify(txService)
        .recordComplianceAudit(
            any(),
            eq(ComplianceCheckType.GAMSTOP),
            eq(ComplianceOutcome.PREVIOUSLY_EXCLUDED),
            eq(player.getId()));
  }

  @Test
  @DisplayName("login with unknown identifier throws 401 INVALID_CREDENTIALS")
  void loginUnknownIdentifierThrowsUnauthorized() {
    when(txService.findPlayerByIdentifier("ghost")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> authService.login(new LoginRequest("ghost", "WrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_CREDENTIALS");
        });
    assertThat(meterRegistry.counter("auth.login.total", "outcome", "invalid_credentials").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName(
      "login on locked account executes dummy BCrypt parity check and throws 423 ACCOUNT_LOCKED")
  void loginLockedAccountThrowsLocked() {
    Player player = activePlayer("locked@example.com", "locked_player", "StrongPass123!");
    when(txService.findPlayerByIdentifier("locked_player")).thenReturn(Optional.of(player));
    when(txService.reserveLoginAttempt(eq(player.getId()), any()))
        .thenReturn(
            new AuthTransactionService.AttemptReservation(false, FIXED_NOW.plusSeconds(600)));

    assertThatThrownBy(() -> authService.login(new LoginRequest("locked_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.LOCKED);
          assertThat(ce.getErrorCode()).isEqualTo("ACCOUNT_LOCKED");
          assertThat(ce.getRetryAfterSeconds()).isEqualTo(600L);
        });

    assertThat(meterRegistry.counter("auth.login.total", "outcome", "account_locked").count())
        .isEqualTo(1.0);
    // H3: dummy BCrypt runs on locked path; stored password hash is never tested while locked.
    verify(passwordEncoder).matches(eq("StrongPass123!"), any());
    verify(passwordEncoder, never()).matches(any(), eq(player.getPasswordHash()));
  }

  @Test
  @DisplayName("login with wrong password reserves the attempt and throws 401 INVALID_CREDENTIALS")
  void loginWrongPasswordReservesAttemptAndThrowsUnauthorized() {
    Player player = activePlayer("p@example.com", "player_one", "StrongPass123!");
    when(txService.findPlayerByIdentifier("player_one")).thenReturn(Optional.of(player));

    assertThatThrownBy(() -> authService.login(new LoginRequest("player_one", "BadPassword1!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_CREDENTIALS");
        });

    assertThat(meterRegistry.counter("auth.login.total", "outcome", "invalid_credentials").count())
        .isEqualTo(1.0);
    verify(txService).reserveLoginAttempt(eq(player.getId()), any());
    verify(txService, never()).clearFailedLogins(any());
  }

  @Test
  @DisplayName(
      "login is rejected with 403 and no tokens when the commit sees a concurrent exclusion")
  void loginExcludedAtCommitIssuesNoTokens() {
    Player player = activePlayer("race@example.com", "race_player", "StrongPass123!");
    when(txService.findPlayerByIdentifier("race_player")).thenReturn(Optional.of(player));
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(txService.commitLogin(eq(player.getId()), any(), any(), any(), any(), anyBoolean()))
        .thenReturn(new AuthTransactionService.LoginCommit.Excluded());

    assertThatThrownBy(() -> authService.login(new LoginRequest("race_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
        });

    assertThat(meterRegistry.counter("auth.login.total", "outcome", "self_excluded").count())
        .isEqualTo(1.0);
    verify(jwtService, never()).issueAccessToken(any(), any());
  }

  @Test
  @DisplayName(
      "BR-SE-4/AC-SE-6: login for SELF_EXCLUDED player with a covering record (PERMANENT or"
          + " unexpired) throws 403 SELF_EXCLUDED before any GAMSTOP call")
  void loginSelfExcludedWithCoveringRecordThrowsForbidden() {
    Player player = activePlayer("se@example.com", "se_player", "StrongPass123!");
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    String expectedIdHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    when(txService.findPlayerByIdentifier("se_player")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(
            player.getId(), player.getEmail(), expectedIdHash))
        .thenReturn(true);

    assertThatThrownBy(() -> authService.login(new LoginRequest("se_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
        });
    assertThat(meterRegistry.counter("auth.login.total", "outcome", "self_excluded").count())
        .isEqualTo(1.0);
    verify(gamstopPort, never()).check(any());
    verify(jwtService, never()).issueAccessToken(any(), any());
  }

  @Test
  @DisplayName(
      "BR-SE-3/AC-SE-5: SELF_EXCLUDED player with no covering record and GAMSTOP NOT_EXCLUDED"
          + " logs in (reactivation happens at commit)")
  void loginSelfExcludedExpiredGamstopNotExcludedReturnsTokens() {
    Player player = activePlayer("expired@example.com", "expired_player", "StrongPass123!");
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    String expectedIdHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    when(txService.findPlayerByIdentifier("expired_player")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(
            player.getId(), player.getEmail(), expectedIdHash))
        .thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.NOT_EXCLUDED);
    when(jwtService.issueAccessToken(player.getId(), "expired_player")).thenReturn("jwt-token");

    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("expired_player", "StrongPass123!"));

    assertThat(session.tokenResponse().accessToken()).isEqualTo("jwt-token");
    assertThat(meterRegistry.counter("auth.login.total", "outcome", "success").count())
        .isEqualTo(1.0);
    verify(txService)
        .recordComplianceAudit(
            any(),
            eq(ComplianceCheckType.GAMSTOP),
            eq(ComplianceOutcome.NOT_EXCLUDED),
            eq(player.getId()));
  }

  @Test
  @DisplayName(
      "BR-SE-3: SELF_EXCLUDED player with no covering record and GAMSTOP PREVIOUSLY_EXCLUDED"
          + " logs in")
  void loginSelfExcludedExpiredGamstopPreviouslyExcludedReturnsTokens() {
    Player player = activePlayer("prev@example.com", "prev_player", "StrongPass123!");
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    when(txService.findPlayerByIdentifier("prev_player")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(any(), any(), any())).thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.PREVIOUSLY_EXCLUDED);
    when(jwtService.issueAccessToken(player.getId(), "prev_player")).thenReturn("jwt-token");

    AuthService.AuthSessionResult session =
        authService.login(new LoginRequest("prev_player", "StrongPass123!"));

    assertThat(session.tokenResponse().accessToken()).isEqualTo("jwt-token");
    verify(txService)
        .recordComplianceAudit(
            any(),
            eq(ComplianceCheckType.GAMSTOP),
            eq(ComplianceOutcome.PREVIOUSLY_EXCLUDED),
            eq(player.getId()));
  }

  @Test
  @DisplayName(
      "BR-SE-3 fail-closed: SELF_EXCLUDED player with no covering record and GAMSTOP EXCLUDED"
          + " gets 403 GAMSTOP_EXCLUDED and no tokens")
  void loginSelfExcludedGamstopExcludedThrowsForbidden() {
    Player player = activePlayer("gs-se@example.com", "gs_se_player", "StrongPass123!");
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    when(txService.findPlayerByIdentifier("gs_se_player")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(any(), any(), any())).thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.EXCLUDED);

    assertThatThrownBy(() -> authService.login(new LoginRequest("gs_se_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAMSTOP_EXCLUDED");
        });
    verify(txService, never()).commitLogin(any(), any(), any(), any(), any(), anyBoolean());
    verify(jwtService, never()).issueAccessToken(any(), any());
  }

  @Test
  @DisplayName(
      "BR-SE-3 fail-closed: SELF_EXCLUDED player with no covering record and GAMSTOP UNAVAILABLE"
          + " gets 503 and no tokens")
  void loginSelfExcludedGamstopUnavailableFailsClosed() {
    Player player = activePlayer("gs-unavail-se@example.com", "gs_unavail_se", "StrongPass123!");
    player.setStatus(PlayerStatus.SELF_EXCLUDED);
    when(txService.findPlayerByIdentifier("gs_unavail_se")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(any(), any(), any())).thenReturn(false);
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.UNAVAILABLE);

    assertThatThrownBy(() -> authService.login(new LoginRequest("gs_unavail_se", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(ce.getErrorCode()).isEqualTo("COMPLIANCE_CHECK_UNAVAILABLE");
        });
    verify(txService, never()).commitLogin(any(), any(), any(), any(), any(), anyBoolean());
    verify(jwtService, never()).issueAccessToken(any(), any());
  }

  @Test
  @DisplayName(
      "login for ACTIVE player whose identityHash matches an active internal self-exclusion throws"
          + " 403 SELF_EXCLUDED")
  void loginActivePlayerMatchedByIdentityHashThrowsForbidden() {
    Player player = activePlayer("second-email@example.com", "second_acct", "StrongPass123!");
    String expectedIdHash =
        identityHashService.computeHash("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA");
    when(txService.findPlayerByIdentifier("second_acct")).thenReturn(Optional.of(player));
    when(txService.hasActiveInternalSelfExclusion(
            player.getId(), player.getEmail(), expectedIdHash))
        .thenReturn(true);

    assertThatThrownBy(() -> authService.login(new LoginRequest("second_acct", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
        });

    assertThat(meterRegistry.counter("auth.login.total", "outcome", "self_excluded").count())
        .isEqualTo(1.0);
    verify(txService)
        .recordComplianceAudit(
            any(),
            eq(ComplianceCheckType.INTERNAL_SELF_EXCLUSION),
            eq(ComplianceOutcome.EXCLUDED),
            eq(player.getId()));
    verify(gamstopPort, never()).check(any());
    verify(jwtService, never()).issueAccessToken(any(), any());
  }

  @Test
  @DisplayName("login when GAMSTOP returns EXCLUDED transitions account and throws 403")
  void loginGamstopExcludedTransitionsAccountAndThrowsForbidden() {
    Player player = activePlayer("gs@example.com", "gs_player", "StrongPass123!");
    when(txService.findPlayerByIdentifier("gs_player")).thenReturn(Optional.of(player));
    when(gamstopPort.check(any())).thenReturn(GamstopOutcome.EXCLUDED);

    assertThatThrownBy(() -> authService.login(new LoginRequest("gs_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAMSTOP_EXCLUDED");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });

    assertThat(meterRegistry.counter("auth.login.total", "outcome", "gamstop_excluded").count())
        .isEqualTo(1.0);
    verify(txService)
        .transitionToSelfExcludedAndRevokeTokens(
            eq(player.getId()),
            any(),
            eq(ComplianceCheckType.GAMSTOP),
            eq(ComplianceOutcome.EXCLUDED));
  }

  @Test
  @DisplayName("login fails closed with 503 when GAMSTOP throws runtime exception")
  void loginGamstopThrowsExceptionFailsClosedWith503() {
    Player player = activePlayer("err@example.com", "err_player", "StrongPass123!");
    when(txService.findPlayerByIdentifier("err_player")).thenReturn(Optional.of(player));
    when(gamstopPort.check(any())).thenThrow(new RuntimeException("timeout"));

    assertThatThrownBy(() -> authService.login(new LoginRequest("err_player", "StrongPass123!")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
          assertThat(ce.getErrorCode()).isEqualTo("COMPLIANCE_CHECK_UNAVAILABLE");
        });
    assertThat(
            meterRegistry.counter("auth.login.total", "outcome", "compliance_unavailable").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("refresh rotates token and returns new pair")
  void refreshValidTokenRotatesAndReturnsPair() {
    UUID playerId = UUID.randomUUID();
    when(txService.rotateRefreshToken(any(), any(), any()))
        .thenReturn(
            new AuthTransactionService.RefreshRotationResult.Rotated(
                playerId, "lucky_player", FIXED_NOW));
    when(jwtService.issueAccessToken(playerId, "lucky_player")).thenReturn("new-jwt");

    AuthService.AuthSessionResult session =
        authService.refresh("rt_01234567890123456789012345678901");

    assertThat(session.tokenResponse().accessToken()).isEqualTo("new-jwt");
    assertThat(session.refreshToken()).startsWith("rt_");
    assertThat(meterRegistry.counter("auth.refresh.total", "outcome", "success").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("refresh rejects reused token with 401 INVALID_REFRESH_TOKEN and ClearCookie")
  void refreshReusedTokenThrowsUnauthorized() {
    when(txService.rotateRefreshToken(any(), any(), any()))
        .thenReturn(
            new AuthTransactionService.RefreshRotationResult.ReuseDetected(UUID.randomUUID()));

    assertThatThrownBy(() -> authService.refresh("rt_01234567890123456789012345678901"))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });
    assertThat(meterRegistry.counter("auth.refresh.total", "outcome", "reuse_detected").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("refresh rejects excluded player with 403 SELF_EXCLUDED and ClearCookie")
  void refreshExcludedPlayerThrowsForbidden() {
    when(txService.rotateRefreshToken(any(), any(), any()))
        .thenReturn(new AuthTransactionService.RefreshRotationResult.PlayerExcluded());

    assertThatThrownBy(() -> authService.refresh("rt_01234567890123456789012345678901"))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });
    assertThat(meterRegistry.counter("auth.refresh.total", "outcome", "self_excluded").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("refresh rejects invalid token with 401 INVALID_REFRESH_TOKEN and ClearCookie")
  void refreshInvalidTokenThrowsUnauthorized() {
    when(txService.rotateRefreshToken(any(), any(), any()))
        .thenReturn(new AuthTransactionService.RefreshRotationResult.Invalid());

    assertThatThrownBy(() -> authService.refresh("rt_01234567890123456789012345678901"))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });
    assertThat(meterRegistry.counter("auth.refresh.total", "outcome", "invalid").count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName(
      "AC-LOG-8: logout revokes hashed refresh token when present and is idempotent when null")
  void logoutValidRequestRevokesTokenAndHandlesMissingToken() {
    String rawToken = "rt_01234567890123456789012345678901";

    authService.logout(rawToken);
    verify(txService).revokeRefreshToken(tokenHashService.sha256Hex(rawToken));

    authService.logout(null);
    authService.logout("   ");
    assertThat(meterRegistry.counter("auth.logout.total", "outcome", "success").count())
        .isEqualTo(3.0);
  }

  private Player activePlayer(String email, String username, String rawPassword) {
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
        username,
        java.util.Objects.requireNonNull(passwordEncoder.encode(rawPassword)),
        PlayerStatus.ACTIVE,
        FIXED_NOW.minusSeconds(86400));
  }
}
