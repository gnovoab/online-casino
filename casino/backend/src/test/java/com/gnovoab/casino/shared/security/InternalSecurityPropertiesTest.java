package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.security.KeyPair;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("InternalSecurityProperties Startup Validation Tests (TM-H1, TM-H2, TM-H4)")
class InternalSecurityPropertiesTest {

  private static final BigDecimal GLOBAL_WAGER = new BigDecimal("10000.00");
  private static final BigDecimal GLOBAL_PAYOUT = new BigDecimal("1000000.00");
  private static final KeyPair PLAYER_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final BigInteger PLAYER_MODULUS =
      ((java.security.interfaces.RSAPublicKey) PLAYER_KEY.getPublic()).getModulus();

  private static final KeyPair SERVICE_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String PEM = ServiceJwtTestSupport.publicPem(SERVICE_KEY);

  private static InternalSecurityProperties.ClientConfig client(
      Map<String, String> keys,
      Set<String> gameIds,
      @Nullable BigDecimal maxWager,
      @Nullable BigDecimal maxPayout) {
    return new InternalSecurityProperties.ClientConfig(keys, gameIds, maxWager, maxPayout);
  }

  private static InternalSecurityProperties properties(
      boolean enabled,
      boolean requireClients,
      int maxTtl,
      int skew,
      @Nullable Map<String, InternalSecurityProperties.ClientConfig> clients) {
    return new InternalSecurityProperties(
        enabled,
        "casino-wallet-internal",
        maxTtl,
        skew,
        requireClients,
        600,
        600,
        600,
        600,
        8192,
        0.60,
        clients);
  }

  private static InternalSecurityProperties valid() {
    return properties(
        true,
        true,
        300,
        30,
        Map.of("slot-engine", client(Map.of("kid-1", PEM), Set.of("classic-3reel"), null, null)));
  }

  @Test
  @DisplayName("Valid configuration with RSA >=2048 and allowed gameIds passes validation")
  void validConfigurationPasses() {
    assertThatCode(() -> valid().validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("audience must be non-blank, trimmed, and distinct from player audience casino-api")
  void audienceValidated() {
    for (String badAudience : new String[] {"", "   ", " casino-wallet-internal ", "casino-api"}) {
      InternalSecurityProperties props =
          new InternalSecurityProperties(
              true,
              badAudience,
              300,
              30,
              true,
              600,
              600,
              600,
              600,
              8192,
              0.60,
              Map.of(
                  "slot-engine",
                  client(Map.of("kid-1", PEM), Set.of("classic-3reel"), null, null)));
      assertThatThrownBy(() -> props.validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("audience");
    }
  }

  @Test
  @DisplayName("max-token-ttl-seconds and clock-skew-seconds bounds are enforced")
  void ttlAndSkewBoundsEnforced() {
    assertThatThrownBy(() ->
            properties(true, true, 301, 30, Map.of())
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max-token-ttl-seconds");
    assertThatThrownBy(() ->
            properties(true, true, 0, 30, Map.of())
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max-token-ttl-seconds");
    assertThatThrownBy(() ->
            properties(true, true, 300, -1, Map.of())
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("clock-skew-seconds");
    assertThatThrownBy(() ->
            properties(true, true, 300, 61, Map.of())
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("clock-skew-seconds");
  }

  @Test
  @DisplayName("Disabled internal services skip unused client key validation (preview denyAll)")
  void disabledConfigurationSkipsClientKeyValidation() {
    assertThatCode(() ->
            properties(
                    false,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("slot-engine-2026-01", ""),
                            Set.of("classic-3reel"),
                            null,
                            null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("When enabled and require-configured-clients=true, clients must be non-empty")
  void clientsRequiredWhenEnabled() {
    assertThatThrownBy(() ->
            properties(true, true, 300, 30, null)
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("clients must be non-empty");
    assertThatCode(() ->
            properties(true, false, 300, 30, null)
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("Rate limits including refund budget must be positive")
  void rateLimitsMustBePositive() {
    for (int[] limits :
        new int[][] {
          {0, 600, 600, 600}, {600, 0, 600, 600}, {600, 600, 0, 600}, {600, 600, 600, 0}
        }) {
      InternalSecurityProperties props =
          new InternalSecurityProperties(
              true,
              "casino-wallet-internal",
              300,
              30,
              true,
              limits[0],
              limits[1],
              limits[2],
              limits[3],
              8192,
              0.60,
              Map.of(
                  "slot-engine",
                  client(Map.of("kid-1", PEM), Set.of("classic-3reel"), null, null)));
      assertThatThrownBy(() -> props.validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("rate limits must be positive");
    }
  }

  @Test
  @DisplayName("Each client requires non-empty keys and allowedGameIds matching the strict regex")
  void clientKeysAndGameIdsValidated() {
    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of("slot-engine", client(Map.of(), Set.of("classic-3reel"), null, null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("keys must be non-empty");

    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of("slot-engine", client(Map.of("kid-1", PEM), Set.of(), null, null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("allowed-game-ids must be non-empty");

    for (String badGameId : new String[] {"Classic-3Reel", "-bad", "has space", "a".repeat(65)}) {
      assertThatThrownBy(() ->
              properties(
                      true,
                      true,
                      300,
                      30,
                      Map.of(
                          "slot-engine",
                          client(Map.of("kid-1", PEM), Set.of(badGameId), null, null)))
                  .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("invalid gameId");
    }
  }

  @Test
  @DisplayName("allowedGameIds must be mutually exclusive across services")
  void gameIdsMustBeMutuallyExclusive() {
    InternalSecurityProperties props =
        properties(
            true,
            true,
            300,
            30,
            Map.of(
                "slot-engine",
                client(Map.of("kid-1", PEM), Set.of("classic-3reel"), null, null),
                "other-service",
                client(Map.of("kid-1", PEM), Set.of("classic-3reel", "fruit-5reel"), null, null)));

    assertThatThrownBy(() -> props.validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("mutually exclusive")
        .hasMessageContaining("classic-3reel");
  }

  @Test
  @DisplayName("Service key strength, PEM parsing, and distinctness from player key are enforced")
  void rsaKeyStrengthAndDistinctnessValidated() {
    KeyPair weakBits = ServiceJwtTestSupport.generateKeyPair(1024);
    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("kid-1", ServiceJwtTestSupport.publicPem(weakBits)),
                            Set.of("classic-3reel"),
                            null,
                            null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least 2048 bits");

    KeyPair weakExponent = ServiceJwtTestSupport.generateWeakExponentKeyPair();
    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("kid-1", ServiceJwtTestSupport.publicPem(weakExponent)),
                            Set.of("classic-3reel"),
                            null,
                            null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least 65537");

    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(Map.of("kid-1", "not-a-pem"), Set.of("classic-3reel"), null, null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Invalid RSA public key PEM");

    BigInteger serviceModulus =
        ((java.security.interfaces.RSAPublicKey) SERVICE_KEY.getPublic()).getModulus();
    assertThatThrownBy(() -> valid().validate(serviceModulus, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("distinct from casino's player JWT public key");
  }

  @Test
  @DisplayName("Per-service amount caps must be >= 0.01, scale <= 2, and <= global caps")
  void perServiceCapsValidated() {
    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("kid-1", PEM),
                            Set.of("classic-3reel"),
                            new BigDecimal("0.00"),
                            null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max-wager-amount must be >= 0.01");

    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("kid-1", PEM),
                            Set.of("classic-3reel"),
                            new BigDecimal("1.001"),
                            null)))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("scale <= 2");

    assertThatThrownBy(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("kid-1", PEM),
                            Set.of("classic-3reel"),
                            null,
                            new BigDecimal("1000000.01"))))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("must be <= global");

    assertThatCode(() ->
            properties(
                    true,
                    true,
                    300,
                    30,
                    Map.of(
                        "slot-engine",
                        client(
                            Map.of("kid-1", PEM),
                            Set.of("classic-3reel"),
                            new BigDecimal("1000.00"),
                            new BigDecimal("250000.00"))))
                .validate(PLAYER_MODULUS, GLOBAL_WAGER, GLOBAL_PAYOUT))
        .doesNotThrowAnyException();
  }
}
