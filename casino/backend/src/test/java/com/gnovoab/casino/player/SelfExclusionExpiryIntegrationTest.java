package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.shared.web.AccountLoginRateLimiter;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * BR-SE-3/AC-SE-5/AC-SE-6: automatic eligibility after temporary self-exclusion expiry, evaluated
 * at login against a mutable clock so the exact expiry boundary ({@code expires_at <= now}) is
 * exercised deterministically. GAMSTOP outcomes are driven by the simulated adapter's email-prefix
 * seam (gamstop-excluded@ / gamstop-previous@ / gamstop-unavailable@).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(SelfExclusionExpiryIntegrationTest.MutableClockTestConfig.class)
@DisplayName("Self-Exclusion Expiry Reactivation at Login (BR-SE-3, AC-SE-5, AC-SE-6)")
class SelfExclusionExpiryIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-12-11T12:00:00Z");
  private static final Instant EXPIRES_AT = BASE.plusSeconds(86_400);

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private RateLimitFilter rateLimitFilter;
  @Autowired private AccountLoginRateLimiter accountLoginRateLimiter;
  @Autowired private MutableClock mutableClock;

  @BeforeEach
  void setUp() {
    mutableClock.setInstant(BASE);
    rateLimitFilter.reset();
    accountLoginRateLimiter.reset();
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-SE-5: login after temporary expiry reactivates the player when GAMSTOP returns"
          + " NOT_EXCLUDED (record inactive, status ACTIVE, tokens issued)")
  void loginAfterExpiryReactivatesWhenGamstopNotExcluded() throws Exception {
    Player player = expiredPlayer("expired@example.com", "expired_player");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(60));

    mockMvc
        .perform(loginRequest("expired_player", "StrongPass123!"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.ACTIVE);
    SelfExclusion persisted = selfExclusionRepository.findAll().getFirst();
    assertThat(persisted.isActive()).isFalse();
    List<RefreshToken> tokens = refreshTokenRepository.findAllByPlayerId(player.getId());
    assertThat(tokens).hasSize(1).allMatch(rt -> !rt.isRevoked());
    assertThat(complianceAuditLogRepository.findAll())
        .anySatisfy(audit -> {
          assertThat(audit.getCheckType().name()).isEqualTo("GAMSTOP");
          assertThat(audit.getOutcome().name()).isEqualTo("NOT_EXCLUDED");
        });
  }

  @Test
  @DisplayName(
      "BR-SE-3 boundary: login exactly at expires_at reactivates (expires_at <= now is expired)")
  void loginExactlyAtExpiryReactivates() throws Exception {
    Player player = expiredPlayer("boundary@example.com", "boundary_player");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT);

    mockMvc
        .perform(loginRequest("boundary_player", "StrongPass123!"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.ACTIVE);
    assertThat(selfExclusionRepository.findAll().getFirst().isActive()).isFalse();
  }

  @Test
  @DisplayName(
      "BR-SE-3 boundary: login one second before expires_at is still blocked with 403"
          + " SELF_EXCLUDED and nothing changes")
  void loginBeforeExpiryIsStillBlocked() throws Exception {
    Player player = expiredPlayer("before@example.com", "before_player");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.minusSeconds(1));

    mockMvc
        .perform(loginRequest("before_player", "StrongPass123!"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(selfExclusionRepository.findAll().getFirst().isActive()).isTrue();
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName("AC-SE-6/BR-SE-4: PERMANENT exclusion (expires_at null) never reactivates")
  void permanentExclusionNeverReactivates() throws Exception {
    Player player = expiredPlayer("permanent@example.com", "permanent_player");
    saveExclusion(player, null);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(31_536_000L));

    mockMvc
        .perform(loginRequest("permanent_player", "StrongPass123!"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(selfExclusionRepository.findAll().getFirst().isActive()).isTrue();
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName(
      "AC-SE-5: GAMSTOP PREVIOUSLY_EXCLUDED also reactivates after expiry when GAMSTOP passes")
  void loginAfterExpiryReactivatesWhenGamstopPreviouslyExcluded() throws Exception {
    Player player = expiredPlayer("gamstop-previous@example.com", "prev_expired");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(60));

    mockMvc
        .perform(loginRequest("prev_expired", "StrongPass123!"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.ACTIVE);
    assertThat(selfExclusionRepository.findAll().getFirst().isActive()).isFalse();
  }

  @Test
  @DisplayName(
      "BR-SE-3 fail-closed: expired player with GAMSTOP EXCLUDED gets 403 GAMSTOP_EXCLUDED and"
          + " stays SELF_EXCLUDED with no tokens")
  void loginAfterExpiryBlockedWhenGamstopExcluded() throws Exception {
    Player player = expiredPlayer("gamstop-excluded@example.com", "gs_expired");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(60));

    mockMvc
        .perform(loginRequest("gs_expired", "StrongPass123!"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"));

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName(
      "BR-SE-3 fail-closed: expired player with GAMSTOP UNAVAILABLE gets 503 and stays"
          + " SELF_EXCLUDED with no tokens")
  void loginAfterExpiryFailsClosedWhenGamstopUnavailable() throws Exception {
    Player player = expiredPlayer("gamstop-unavailable@example.com", "gs_unavail_expired");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(60));

    mockMvc
        .perform(loginRequest("gs_unavail_expired", "StrongPass123!"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("COMPLIANCE_CHECK_UNAVAILABLE"));

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName(
      "GAMSTOP-origin SELF_EXCLUDED (no internal record): live GAMSTOP still EXCLUDED keeps the"
          + " player blocked with 403 GAMSTOP_EXCLUDED")
  void gamstopOriginStillExcludedStaysBlocked() throws Exception {
    Player player =
        savePlayer(
            "gamstop-excluded@example.com",
            "gs_origin_blocked",
            "StrongPass123!",
            PlayerStatus.SELF_EXCLUDED);

    mockMvc
        .perform(loginRequest("gs_origin_blocked", "StrongPass123!"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"));

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName(
      "GAMSTOP-origin SELF_EXCLUDED (no internal record): live GAMSTOP NOT_EXCLUDED reactivates"
          + " at login")
  void gamstopOriginClearedReactivates() throws Exception {
    Player player =
        savePlayer(
            "gs-origin-clear@example.com",
            "gs_origin_clear",
            "StrongPass123!",
            PlayerStatus.SELF_EXCLUDED);

    mockMvc
        .perform(loginRequest("gs_origin_clear", "StrongPass123!"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accessToken").isNotEmpty());

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.ACTIVE);
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
        .hasSize(1)
        .allMatch(rt -> !rt.isRevoked());
  }

  @Test
  @DisplayName(
      "Wrong password at/after expiry does not reactivate: 401, status and record unchanged")
  void wrongPasswordAfterExpiryDoesNotReactivate() throws Exception {
    Player player = expiredPlayer("wrongpw@example.com", "wrongpw_player");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(60));

    mockMvc
        .perform(loginRequest("wrongpw_player", "WrongPass123!"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));

    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(selfExclusionRepository.findAll().getFirst().isActive()).isTrue();
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId())).isEmpty();
  }

  @Test
  @DisplayName(
      "Concurrent logins at expiry: both succeed, player ends ACTIVE, record inactive, both"
          + " sessions issued and none revoked")
  void concurrentLoginsAtExpiryBothSucceedAndReactivateOnce() throws Exception {
    Player player = expiredPlayer("race@example.com", "race_expired");
    saveExclusion(player, EXPIRES_AT);
    mutableClock.setInstant(EXPIRES_AT.plusSeconds(60));

    int threads = 2;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
    AtomicReference<AuthService.AuthSessionResult> dummy = new AtomicReference<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                AuthService.AuthSessionResult result =
                    authService.login(
                        new com.gnovoab.casino.player.domain.LoginRequest(
                            "race_expired", "StrongPass123!"));
                dummy.set(result);
              } catch (Throwable t) {
                unexpected.add(t);
              }
            }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<?> f : futures) {
        f.get(30, TimeUnit.SECONDS);
      }
    }

    assertThat(unexpected).isEmpty();
    assertThat(playerRepository.findById(player.getId()))
        .map(Player::getStatus)
        .contains(PlayerStatus.ACTIVE);
    assertThat(selfExclusionRepository.findAll().getFirst().isActive()).isFalse();
    assertThat(refreshTokenRepository.findAllByPlayerId(player.getId()))
        .hasSize(threads)
        .allMatch(rt -> !rt.isRevoked());
  }

  private Player expiredPlayer(String email, String username) {
    return savePlayer(email, username, "StrongPass123!", PlayerStatus.SELF_EXCLUDED);
  }

  private void saveExclusion(Player player, @Nullable Instant expiresAt) {
    selfExclusionRepository.save(
        new SelfExclusion(
            UUID.randomUUID(),
            player.getId(),
            player.getEmail(),
            "dummy-hash",
            expiresAt == null ? "PERMANENT" : "SIX_MONTHS",
            BASE.minusSeconds(86_400),
            expiresAt,
            true,
            BASE.minusSeconds(86_400)));
  }

  private Player savePlayer(
      String email, String username, String rawPassword, PlayerStatus status) {
    return playerRepository.save(
        new Player(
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
            Objects.requireNonNull(passwordEncoder.encode(rawPassword)),
            status,
            mutableClock.instant()));
  }

  private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
      loginRequest(String identifier, String password) {
    return post("/v1/auth/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"identifier\":\"" + identifier + "\",\"password\":\"" + password + "\"}");
  }

  static final class MutableClock extends Clock {
    private final AtomicReference<Instant> instant;

    MutableClock(Instant initial) {
      this.instant = new AtomicReference<>(initial);
    }

    void setInstant(Instant newInstant) {
      instant.set(newInstant);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Objects.requireNonNull(instant.get());
    }
  }

  @TestConfiguration
  static class MutableClockTestConfig {
    static final MutableClock MUTABLE_CLOCK = new MutableClock(BASE);

    // Single @Primary bean: MutableClock is a Clock, so Clock injection points resolve here
    // without clashing with ClockConfig's "clock" bean name.
    @Bean
    @Primary
    MutableClock mutableClock() {
      return MUTABLE_CLOCK;
    }
  }
}
