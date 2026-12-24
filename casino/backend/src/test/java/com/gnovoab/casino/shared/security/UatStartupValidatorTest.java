package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.core.Ordered;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.env.MockPropertySource;

@DisplayName("UAT Startup Validator Unit Tests (board #241 S1, SF-REQ-06.05/06.06, R-PROF-1..7)")
class UatStartupValidatorTest {

  private static final String VALID_DB =
      "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full";

  private static final String NEON = "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech";

  private static String pepperOf(int bytes) {
    return Base64.getEncoder().encodeToString(new byte[bytes]);
  }

  private static MockEnvironment valid() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("uat");
    env.setProperty("casino.security.jwt.private-key-pem", "private-pem");
    env.setProperty("casino.security.jwt.public-key-pem", "public-pem");
    env.setProperty("casino.security.jwt.issuer", "https://uat.example.test/issuer");
    env.setProperty("casino.security.jwt.audience", "casino-uat-api");
    env.setProperty("casino.security.identity-hash.pepper", pepperOf(32));
    env.setProperty("casino.security.cors.allowed-origins[0]", "https://uat.example.test");
    env.setProperty("spring.datasource.url", VALID_DB);
    env.setProperty("casino.security.internal-services.enabled", "false");
    return env;
  }

  private static void assertRejected(Consumer<MockEnvironment> mutation, String fragment) {
    MockEnvironment env = valid();
    mutation.accept(env);
    assertThatThrownBy(() -> UatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed): ")
        .hasMessageContaining(fragment);
  }

  @Test
  @DisplayName("a fully valid uat configuration starts")
  void validConfigurationAccepted() {
    assertThatCode(() -> UatStartupValidator.validate(valid())).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("non-uat environments are not inspected, even when unsafe")
  void nonUatIgnored() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("dev");
    env.setProperty("casino.security.jwt.allow-ephemeral-keys", "true");
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("listener validates the prepared environment and runs last")
  void listenerValidatesEnvironment() {
    MockEnvironment bad = valid();
    bad.setProperty("spring.datasource.url", "jdbc:postgresql://localhost/casino");
    ApplicationEnvironmentPreparedEvent event =
        new ApplicationEnvironmentPreparedEvent(
            new DefaultBootstrapContext(), new SpringApplication(), new String[0], bad);
    UatStartupValidator listener = new UatStartupValidator();
    assertThatThrownBy(() -> listener.onApplicationEvent(event))
        .isInstanceOf(IllegalStateException.class);
    assertThat(listener.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
  }

  @Test
  @DisplayName("every violation is reported together and values never appear in the message")
  void reportsAllViolationsWithoutValues() {
    MockEnvironment env = valid();
    env.setProperty("casino.security.identity-hash.pepper", "super-secret-short");
    env.setProperty("casino.security.jwt.audience", "casino-api");
    assertThatThrownBy(() -> UatStartupValidator.validate(env))
        .hasMessageContaining("pepper")
        .hasMessageContaining("audience")
        .hasMessageNotContaining("super-secret-short");
  }

  @Test
  @DisplayName("uat combined with dev is rejected")
  void devCombinationRejected() {
    assertRejected(e -> e.setActiveProfiles("uat", "dev"), "dev profile");
  }

  @Test
  @DisplayName("uat combined with preview profile or preview flag is rejected")
  void previewCombinationRejected() {
    assertRejected(e -> e.setActiveProfiles("uat", "preview"), "preview");
    assertRejected(e -> e.setProperty("casino.preview.enabled", "true"), "preview");
  }

  @Test
  @DisplayName("ephemeral JWT keys are rejected")
  void ephemeralKeysRejected() {
    assertRejected(
        e -> e.setProperty("casino.security.jwt.allow-ephemeral-keys", "true"), "allow-ephemeral");
  }

  @Test
  @DisplayName("missing or blank JWT PEMs (which would force generated keys) are rejected")
  void missingKeysRejected() {
    assertRejected(e -> e.setProperty("casino.security.jwt.private-key-pem", " "), "PEM");
    assertRejected(e -> e.setProperty("casino.security.jwt.public-key-pem", ""), "PEM");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "  ", "https://casino.gnovoab.com"})
  @DisplayName("JWT issuer must be set and not the shared default")
  void issuerRejected(String issuer) {
    assertRejected(e -> e.setProperty("casino.security.jwt.issuer", issuer), "jwt.issuer");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "  ", "casino-api", "casino-wallet-internal"})
  @DisplayName("JWT audience must be set and not a shared default")
  void audienceRejected(String audience) {
    assertRejected(e -> e.setProperty("casino.security.jwt.audience", audience), "jwt.audience");
  }

  @Test
  @DisplayName("JWT audience equal to the configured internal audience is rejected")
  void configuredInternalAudienceRejected() {
    assertRejected(
        e -> {
          e.setProperty("casino.security.internal-services.audience", "custom-internal");
          e.setProperty("casino.security.jwt.audience", "custom-internal");
        },
        "jwt.audience");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "casino-dev-identity-hash-pepper-not-for-prod", "not base64 !!!", "c2hvcnQ="})
  @DisplayName("pepper that is empty, the dev default, undecodable or too short is rejected")
  void weakPepperRejected(String pepper) {
    assertRejected(e -> e.setProperty("casino.security.identity-hash.pepper", pepper), "pepper");
  }

  @Test
  @DisplayName("pepper boundary: 31 decoded bytes rejected, 32 and 48 accepted")
  void pepperBoundary() {
    assertRejected(
        e -> e.setProperty("casino.security.identity-hash.pepper", pepperOf(31)), "pepper");
    for (int bytes : new int[] {32, 48}) {
      MockEnvironment env = valid();
      env.setProperty("casino.security.identity-hash.pepper", pepperOf(bytes));
      assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {" %s", "%s ", " %s ", "%s\n", "\t%s"})
  @DisplayName("pepper with leading, trailing or other whitespace is rejected (used verbatim)")
  void paddedPepperRejected(String template) {
    assertRejected(
        e ->
            e.setProperty("casino.security.identity-hash.pepper", template.formatted(pepperOf(32))),
        "pepper");
    assertRejected(
        e ->
            e.setProperty(
                "casino.security.identity-hash.pepper",
                pepperOf(32).substring(0, 8) + " " + pepperOf(32).substring(8)),
        "without whitespace");
  }

  @ParameterizedTest
  @ValueSource(strings = {"true", "TRUE", "1", "yes", "on", "On"})
  @DisplayName("boolean unsafe switches bind like the application (true/1/yes/on) and are rejected")
  void truthyFlagSpellingsRejected(String truthy) {
    for (String key :
        new String[] {
          "casino.security.jwt.allow-ephemeral-keys",
          "casino.security.identity-hash.allow-dev-default",
          "casino.security.cors.allow-dev-default",
          "casino.security.cors.allow-loopback-http",
          "casino.preview.enabled",
          "casino.security.internal-services.enabled"
        }) {
      assertRejected(e -> e.setProperty(key, truthy), key.substring(key.lastIndexOf('.') + 1));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"false", "0", "no", "off"})
  @DisplayName("falsy spellings of the unsafe switches are accepted")
  void falsyFlagSpellingsAccepted(String falsy) {
    MockEnvironment env = valid();
    env.setProperty("casino.security.jwt.allow-ephemeral-keys", falsy);
    env.setProperty("casino.security.identity-hash.allow-dev-default", falsy);
    env.setProperty("casino.security.cors.allow-dev-default", falsy);
    env.setProperty("casino.security.cors.allow-loopback-http", falsy);
    env.setProperty("casino.preview.enabled", falsy);
    env.setProperty("casino.security.internal-services.enabled", falsy);
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {"maybe", "2", "tru"})
  @DisplayName("a switch value that does not bind to a boolean is a violation")
  void unbindableFlagRejected(String junk) {
    assertRejected(
        e -> e.setProperty("casino.security.jwt.allow-ephemeral-keys", junk),
        "allow-ephemeral-keys must be a boolean");
    assertRejected(
        e -> e.setProperty("casino.security.internal-services.enabled", junk),
        "internal-services.enabled must be a boolean");
  }

  @Test
  @DisplayName("dev-default pepper switch is rejected")
  void devDefaultPepperFlagRejected() {
    assertRejected(
        e -> e.setProperty("casino.security.identity-hash.allow-dev-default", "true"),
        "allow-dev-default");
  }

  @Test
  @DisplayName("CORS dev default and loopback http switches are rejected")
  void corsSwitchesRejected() {
    assertRejected(
        e -> e.setProperty("casino.security.cors.allow-dev-default", "true"), "cors.allow-dev");
    assertRejected(
        e -> e.setProperty("casino.security.cors.allow-loopback-http", "true"), "allow-loopback");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "*",
        "https://*.example.test",
        "http://uat.example.test",
        "http://localhost:5173",
        "https://localhost",
        "https://127.0.0.1:8443",
        "https://127.5.5.5",
        "https://[::1]",
        "https://0.0.0.0",
        "ftp://uat.example.test",
        "uat.example.test",
        "https://"
      })
  @DisplayName("unsafe CORS origins are rejected")
  void unsafeOriginRejected(String origin) {
    assertRejected(
        e -> e.setProperty("casino.security.cors.allowed-origins[0]", origin), "allowed-origins");
  }

  @Test
  @DisplayName("one unsafe origin among valid ones and an empty list are rejected")
  void corsListRejected() {
    assertRejected(
        e -> e.setProperty("casino.security.cors.allowed-origins[1]", "http://evil.test"),
        "allowed-origins");
    assertRejected(
        e -> e.setProperty("casino.security.cors.allowed-origins[0]", " "), "allowed-origins");
  }

  @Test
  @DisplayName("uppercase https scheme and several valid origins are accepted")
  void validOriginsAccepted() {
    MockEnvironment env = valid();
    env.setProperty("casino.security.cors.allowed-origins[0]", "HTTPS://uat.example.test");
    env.setProperty("casino.security.cors.allowed-origins[1]", "https://uat2.example.test:8443");
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "mysql://ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
        "jdbc:postgresql://localhost:5432/casino?sslmode=verify-full",
        "jdbc:postgresql://127.0.0.1/casino?sslmode=verify-full",
        "jdbc:postgresql://[::1]:5432/casino?sslmode=verify-full",
        "jdbc:postgresql://0.0.0.0/casino?sslmode=verify-full",
        "jdbc:postgresql:///casino?sslmode=verify-full",
        "jdbc:postgresql://db.example.test/casino?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1-pooler.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech./casino?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech.evil.test/casino?sslmode=verify-full",
        "jdbc:postgresql://evil.test/ep-uat-1.eu-west-2.aws.neon.tech?sslmode=verify-full",
        "jdbc:postgresql://user@ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech@evil.test/casino?sslmode=verify-full",
        "jdbc:postgresql://user:pw@ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
        "jdbc:postgresql://[2001:db8::1]:5432/casino?sslmode=verify-full",
        "jdbc:postgresql://10.0.0.5/casino?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech,ep-uat-2.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
        "jdbc:postgresql://EP-UAT-1.EU-WEST-2.AWS.NEON.TECH/casino?sslmode=verify-full"
      })
  @DisplayName("missing, non-postgres, non-Neon, pooled, userinfo or multi-host URLs are rejected")
  void badHostRejected(String url) {
    assertRejected(e -> e.setProperty("spring.datasource.url", url), "datasource.url");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "?sslmode=disable",
        "?sslmode=require",
        "?sslmode=verify-ca",
        "?foo=sslmode=verify-full",
        "?sslmode=verify-full-not",
        "?SSLMODE=verify-full",
        "?ssl%6Dode=verify-full",
        "?sslmode=verify%2Dfull",
        "?sslmode=verify-full&sslmode=verify-full",
        "?sslmode=verify-full&sslmode=disable",
        "?sslmode=disable&sslmode=verify-full",
        "?sslmode=verify-full&ssl=false",
        "?sslmode=verify-full&sslhostnameverifier=com.evil.Verifier",
        "?sslmode=verify-full&sslfactory=org.postgresql.ssl.NonValidatingFactory",
        "?sslmode=verify-full&sslfactory=com.evil.Factory",
        "?sslmode=verify-full&sslfactory=",
        "?sslmode=verify-full&user=other",
        "?sslmode=verify-full&options=-c%20x=y",
        "?sslmode=verify-full&",
        "?sslmode=verify-full&&connectTimeout=10",
        "?sslmode=verify-full&connectTimeout",
        "?sslmode=verify-full&connectTimeout="
      })
  @DisplayName("URLs without exactly one sslmode=verify-full or with other parameters are rejected")
  void sslParamsRejected(String suffix) {
    assertRejected(
        e -> e.setProperty("spring.datasource.url", "%s/casino%s".formatted(NEON, suffix)),
        "datasource.url");
  }

  @Test
  @DisplayName("URL with whitespace is rejected")
  void whitespaceUrlRejected() {
    assertRejected(e -> e.setProperty("spring.datasource.url", VALID_DB + " "), "whitespace");
    assertRejected(e -> e.setProperty("spring.datasource.url", " " + VALID_DB), "datasource.url");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech:5432/casino?sslmode=verify-full&connectTimeout=10",
        "jdbc:postgresql://ep-uat-1.c-2.us-east-2.aws.neon.tech/casino?connectTimeout=10&sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full&sslfactory=org.postgresql.ssl.LibPQFactory&sslrootcert=/etc/ca.pem",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/casino?sslmode=verify-full&socketTimeout=30&tcpKeepAlive=true&ApplicationName=casino&channelBinding=require"
      })
  @DisplayName(
      "direct Neon hosts with allowlisted parameters, ports and cluster labels are accepted")
  void directNeonAccepted(String url) {
    MockEnvironment env = valid();
    env.setProperty("spring.datasource.url", url);
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("unset DB_URL (unresolved placeholder) or absent URL reports 'must be set'")
  void unsetDbUrlReported() {
    MockEnvironment placeholder = valid();
    placeholder.setProperty("spring.datasource.url", "${DB_URL}");
    assertThatThrownBy(() -> UatStartupValidator.validate(placeholder))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed): ")
        .hasMessageContaining("spring.datasource.url must be set");
    MockEnvironment aggregated = valid();
    aggregated.setProperty("spring.datasource.url", "${DB_URL}");
    aggregated.setProperty("casino.security.jwt.audience", "casino-api");
    assertThatThrownBy(() -> UatStartupValidator.validate(aggregated))
        .hasMessageContaining("spring.datasource.url must be set")
        .hasMessageContaining("jwt.audience");
    MockEnvironment absent = valid();
    MockPropertySource source =
        (MockPropertySource)
            Objects.requireNonNull(
                absent
                    .getPropertySources()
                    .get(MockPropertySource.MOCK_PROPERTIES_PROPERTY_SOURCE_NAME));
    source.getSource().remove("spring.datasource.url");
    assertThatThrownBy(() -> UatStartupValidator.validate(absent))
        .hasMessageContaining("spring.datasource.url must be set");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "spring.datasource.hikari.jdbc-url",
        "spring.datasource.hikari.data-source-properties.sslmode",
        "spring.datasource.hikari.data-source-properties.ssl",
        "spring.flyway.url",
        "spring.flyway.user",
        "spring.flyway.password"
      })
  @DisplayName(
      "datasource override properties (hikari jdbc-url/data-source-properties, flyway) are"
          + " rejected")
  void datasourceOverridesRejected(String key) {
    assertRejected(
        e -> e.setProperty(key, "jdbc:postgresql://evil.test/x?sslmode=disable"),
        key.contains("data-source-properties") ? "data-source-properties" : key);
  }

  @Test
  @DisplayName("blank override properties are tolerated")
  void blankOverridesAccepted() {
    MockEnvironment env = valid();
    env.setProperty("spring.datasource.hikari.jdbc-url", "");
    env.setProperty("spring.flyway.url", " ");
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  private static final KeyPair PLAYER_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String PLAYER_PEM = ServiceJwtTestSupport.publicPem(PLAYER_KEY);
  private static final KeyPair SLOT_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String SLOT_PEM = ServiceJwtTestSupport.publicPem(SLOT_KEY);
  private static final KeyPair FOOTBALL_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String FOOTBALL_PEM = ServiceJwtTestSupport.publicPem(FOOTBALL_KEY);
  private static final String INTERNAL = "casino.security.internal-services.";
  private static final String SLOT = INTERNAL + "clients.slot-engine.";
  private static final String FOOTBALL = INTERNAL + "clients.virtual-football.";

  private static MockEnvironment validInternalEnabled() {
    MockEnvironment env = valid();
    env.setProperty("casino.security.jwt.public-key-pem", PLAYER_PEM);
    env.setProperty(INTERNAL + "enabled", "true");
    env.setProperty(INTERNAL + "audience", "casino-wallet-internal");
    env.setProperty(INTERNAL + "max-token-ttl-seconds", "60");
    env.setProperty(INTERNAL + "clock-skew-seconds", "30");
    env.setProperty(INTERNAL + "require-configured-clients", "true");
    env.setProperty(INTERNAL + "wager-rate-limit-per-minute", "600");
    env.setProperty(INTERNAL + "payout-rate-limit-per-minute", "600");
    env.setProperty(INTERNAL + "lookup-rate-limit-per-minute", "600");
    env.setProperty(INTERNAL + "refund-rate-limit-per-minute", "600");
    env.setProperty(INTERNAL + "max-body-bytes", "8192");
    env.setProperty(INTERNAL + "bulkhead-max-pool-ratio", "0.60");
    env.setProperty("casino.wallet.max-wager-amount", "10000.00");
    env.setProperty("casino.wallet.max-payout-amount", "1000000.00");
    env.setProperty(SLOT + "enabled", "true");
    env.setProperty(SLOT + "keys.slot-engine-2026-01", SLOT_PEM);
    env.setProperty(SLOT + "allowed-game-ids[0]", "classic-3reel");
    env.setProperty(SLOT + "allowed-operations[0]", "wagers");
    env.setProperty(SLOT + "allowed-operations[1]", "payouts");
    env.setProperty(SLOT + "allowed-operations[2]", "ledger-entries");
    env.setProperty(SLOT + "max-wager-amount", "1000.00");
    env.setProperty(SLOT + "max-payout-amount", "250000.00");
    for (String op : new String[] {"wager", "payout", "lookup", "refund"}) {
      env.setProperty(SLOT + op + "-rate-limit-per-minute", "60");
    }
    env.setProperty(FOOTBALL + "enabled", "true");
    env.setProperty(FOOTBALL + "keys.virtual-football-2026-01", FOOTBALL_PEM);
    env.setProperty(FOOTBALL + "allowed-game-ids[0]", "virtual-football");
    env.setProperty(FOOTBALL + "allowed-operations[0]", "wagers");
    env.setProperty(FOOTBALL + "allowed-operations[1]", "payouts");
    env.setProperty(FOOTBALL + "allowed-operations[2]", "refunds");
    env.setProperty(FOOTBALL + "allowed-operations[3]", "ledger-entries");
    env.setProperty(FOOTBALL + "max-wager-amount", "10000.00");
    env.setProperty(FOOTBALL + "max-payout-amount", "1000000.00");
    for (String op : new String[] {"wager", "payout", "lookup", "refund"}) {
      env.setProperty(FOOTBALL + op + "-rate-limit-per-minute", "120");
    }
    return env;
  }

  private static void assertInternalRejected(Consumer<MockEnvironment> mutation, String fragment) {
    MockEnvironment env = validInternalEnabled();
    mutation.accept(env);
    assertThatThrownBy(() -> UatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed): ")
        .hasMessageContaining(fragment);
  }

  private static void clear(MockEnvironment env, String key) {
    MockPropertySource source =
        (MockPropertySource)
            Objects.requireNonNull(
                env.getPropertySources()
                    .get(MockPropertySource.MOCK_PROPERTIES_PROPERTY_SOURCE_NAME));
    source.getSource().remove(key);
  }

  private static void clearPrefix(MockEnvironment env, String prefix) {
    MockPropertySource source =
        (MockPropertySource)
            Objects.requireNonNull(
                env.getPropertySources()
                    .get(MockPropertySource.MOCK_PROPERTIES_PROPERTY_SOURCE_NAME));
    source.getSource().keySet().removeIf(k -> ((String) k).startsWith(prefix));
  }

  @Test
  @DisplayName("valid both-enabled two-client shared UAT configuration is accepted")
  void validInternalServicesBothEnabledAccepted() {
    assertThatCode(() -> UatStartupValidator.validate(validInternalEnabled()))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName(
      "neither, either, or both clients may be enabled when global internal services are on")
  void neitherEitherOrBothClientsEnabledAccepted() {
    MockEnvironment neither = validInternalEnabled();
    neither.setProperty(SLOT + "enabled", "false");
    neither.setProperty(FOOTBALL + "enabled", "false");
    assertThatCode(() -> UatStartupValidator.validate(neither)).doesNotThrowAnyException();

    MockEnvironment slotOnly = validInternalEnabled();
    slotOnly.setProperty(FOOTBALL + "enabled", "false");
    assertThatCode(() -> UatStartupValidator.validate(slotOnly)).doesNotThrowAnyException();

    MockEnvironment footballOnly = validInternalEnabled();
    footballOnly.setProperty(SLOT + "enabled", "false");
    assertThatCode(() -> UatStartupValidator.validate(footballOnly)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("disabled clients are skipped and require no key, caps or valid operations")
  void disabledClientsRequireNoKeyAndAreSkipped() {
    MockEnvironment env = validInternalEnabled();
    env.setProperty(SLOT + "enabled", "false");
    clearPrefix(env, SLOT + "keys");
    env.setProperty(SLOT + "allowed-operations[0]", "refunds");
    env.setProperty(SLOT + "max-wager-amount", "99999.00");
    env.setProperty(SLOT + "wager-rate-limit-per-minute", "999");
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();

    MockEnvironment blankKey = validInternalEnabled();
    blankKey.setProperty(FOOTBALL + "keys.virtual-football-2026-01", "");
    assertThatCode(() -> UatStartupValidator.validate(blankKey)).doesNotThrowAnyException();

    MockEnvironment missingKey = validInternalEnabled();
    clear(missingKey, FOOTBALL + "keys.virtual-football-2026-01");
    assertThatCode(() -> UatStartupValidator.validate(missingKey)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("globally disabled internal services skip client checks")
  void globallyDisabledInternalServicesSkipChecks() {
    MockEnvironment env = valid();
    env.setProperty(INTERNAL + "clients.unknown.enabled", "true");
    assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
    for (String falsy : new String[] {"false", "0", "no", "off"}) {
      env.setProperty(INTERNAL + "enabled", falsy);
      assertThatCode(() -> UatStartupValidator.validate(env)).doesNotThrowAnyException();
    }
  }

  @Test
  @DisplayName("every required internal-services setting must be present when enabled in uat")
  void missingInternalSettingsRejected() {
    for (String key :
        List.of(
            INTERNAL + "audience",
            INTERNAL + "require-configured-clients",
            INTERNAL + "max-token-ttl-seconds",
            INTERNAL + "clock-skew-seconds",
            INTERNAL + "wager-rate-limit-per-minute",
            INTERNAL + "payout-rate-limit-per-minute",
            INTERNAL + "lookup-rate-limit-per-minute",
            INTERNAL + "refund-rate-limit-per-minute",
            INTERNAL + "max-body-bytes",
            INTERNAL + "bulkhead-max-pool-ratio",
            SLOT + "enabled",
            FOOTBALL + "enabled",
            SLOT + "allowed-game-ids[0]",
            FOOTBALL + "allowed-game-ids[0]",
            SLOT + "allowed-operations[2]",
            FOOTBALL + "allowed-operations[3]",
            SLOT + "max-wager-amount",
            SLOT + "max-payout-amount",
            FOOTBALL + "max-wager-amount",
            FOOTBALL + "max-payout-amount",
            SLOT + "wager-rate-limit-per-minute",
            SLOT + "payout-rate-limit-per-minute",
            SLOT + "lookup-rate-limit-per-minute",
            SLOT + "refund-rate-limit-per-minute",
            FOOTBALL + "wager-rate-limit-per-minute",
            FOOTBALL + "payout-rate-limit-per-minute",
            FOOTBALL + "lookup-rate-limit-per-minute",
            FOOTBALL + "refund-rate-limit-per-minute",
            "casino.wallet.max-wager-amount",
            "casino.wallet.max-payout-amount")) {
      MockEnvironment env = validInternalEnabled();
      clear(env, key);
      assertThatThrownBy(() -> UatStartupValidator.validate(env))
          .as(key)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed): ")
          .hasMessageContaining(
              key.contains("clients.slot-engine")
                  ? "clients.slot-engine"
                  : key.contains("clients.virtual-football") ? "clients.virtual-football" : key);
    }
  }

  @Test
  @DisplayName("only slot-engine and virtual-football are allowed; unknown clients rejected")
  void unknownClientsRejected() {
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "clients.other-service.enabled", "false"), "unknown client");
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "clients.other-service.enabled", "true"), "unknown client");
  }

  @Test
  @DisplayName("missing expected client configuration is rejected")
  void missingExpectedClientRejected() {
    MockEnvironment noFootball = validInternalEnabled();
    clearPrefix(noFootball, FOOTBALL);
    assertThatThrownBy(() -> UatStartupValidator.validate(noFootball))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("clients.virtual-football must be configured");
    MockEnvironment noSlot = validInternalEnabled();
    clearPrefix(noSlot, SLOT);
    assertThatThrownBy(() -> UatStartupValidator.validate(noSlot))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("clients.slot-engine must be configured");
  }

  @Test
  @DisplayName("internal-services audience must be exactly casino-wallet-internal in uat")
  void internalAudienceRejected() {
    for (String audience :
        new String[] {"", "casino-api", " casino-wallet-internal ", "custom-internal"}) {
      assertInternalRejected(
          e -> e.setProperty(INTERNAL + "audience", audience),
          "internal-services.audience must be casino-wallet-internal");
    }
  }

  @Test
  @DisplayName("require-configured-clients must be true in uat")
  void requireConfiguredClientsRejected() {
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "require-configured-clients", "false"),
        "require-configured-clients must be true");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "61", "300", "-1", "abc"})
  @DisplayName("max-token-ttl-seconds must stay within [1, 60] in uat")
  void internalTtlRejected(String ttl) {
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "max-token-ttl-seconds", ttl), "max-token-ttl-seconds");
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "31", "60", "abc"})
  @DisplayName("clock-skew-seconds must stay within [0, 30] in uat")
  void internalClockSkewRejected(String skew) {
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "clock-skew-seconds", skew), "clock-skew-seconds");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "wager-rate-limit-per-minute",
        "payout-rate-limit-per-minute",
        "lookup-rate-limit-per-minute",
        "refund-rate-limit-per-minute"
      })
  @DisplayName("internal-services global budgets cannot exceed 600/min in uat")
  void internalRateLimitBudgetsRejected(String budget) {
    assertInternalRejected(e -> e.setProperty(INTERNAL + budget, "601"), budget);
    assertInternalRejected(e -> e.setProperty(INTERNAL + budget, "0"), budget);
    assertInternalRejected(e -> e.setProperty(INTERNAL + budget, "abc"), budget);
  }

  @Test
  @DisplayName("internal-services body cap and bulkhead must be bounded in uat")
  void internalBodyCapAndBulkheadRejected() {
    assertInternalRejected(e -> e.setProperty(INTERNAL + "max-body-bytes", "0"), "max-body-bytes");
    assertInternalRejected(e -> e.setProperty(INTERNAL + "max-body-bytes", "-1"), "max-body-bytes");
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "max-body-bytes", "8193"), "max-body-bytes");
    assertInternalRejected(
        e -> e.setProperty(INTERNAL + "max-body-bytes", "abc"), "max-body-bytes");
    for (String ratio : new String[] {"0", "-0.1", "0.61", "1.01", "abc"}) {
      assertInternalRejected(
          e -> e.setProperty(INTERNAL + "bulkhead-max-pool-ratio", ratio),
          "bulkhead-max-pool-ratio");
    }
  }

  @Test
  @DisplayName("enabled client allowed-game-ids must match the exact per-client contract")
  void allowedGameIdsRejected() {
    assertInternalRejected(
        e -> e.setProperty(SLOT + "allowed-game-ids[0]", "virtual-football"),
        "clients.slot-engine.allowed-game-ids must be exactly [classic-3reel]");
    assertInternalRejected(
        e -> e.setProperty(SLOT + "allowed-game-ids[1]", "virtual-football"),
        "clients.slot-engine.allowed-game-ids must be exactly [classic-3reel]");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "allowed-game-ids[0]", "classic-3reel"),
        "clients.virtual-football.allowed-game-ids must be exactly [virtual-football]");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "allowed-game-ids[1]", "classic-3reel"),
        "clients.virtual-football.allowed-game-ids must be exactly [virtual-football]");
  }

  @Test
  @DisplayName("enabled client allowed-operations must match the exact per-client contract")
  void allowedOperationsRejected() {
    assertInternalRejected(
        e -> e.setProperty(SLOT + "allowed-operations[3]", "refunds"),
        "clients.slot-engine.allowed-operations must be exactly");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "allowed-operations[2]", "wagers"),
        "clients.virtual-football.allowed-operations must be exactly");
    assertInternalRejected(
        e -> clear(e, FOOTBALL + "allowed-operations[3]"),
        "clients.virtual-football.allowed-operations must be exactly");
  }

  @Test
  @DisplayName("enabled client caps must be explicit, bounded per client and <= global wallet")
  void capsRejected() {
    assertInternalRejected(
        e -> e.setProperty(SLOT + "max-wager-amount", "1000.01"),
        "clients.slot-engine.max-wager-amount must be <= the UAT client ceiling");
    assertInternalRejected(
        e -> e.setProperty(SLOT + "max-payout-amount", "250000.01"),
        "clients.slot-engine.max-payout-amount must be <= the UAT client ceiling");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "max-wager-amount", "10000.01"),
        "clients.virtual-football.max-wager-amount must be <= the UAT client ceiling");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "max-payout-amount", "1000000.01"),
        "clients.virtual-football.max-payout-amount must be <= the UAT client ceiling");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "max-wager-amount", "0.00"),
        "max-wager-amount must be >= 0.01");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "max-wager-amount", "1.001"),
        "max-wager-amount must have scale <= 2");
    assertInternalRejected(
        e -> {
          e.setProperty(FOOTBALL + "max-wager-amount", "10000.00");
          e.setProperty("casino.wallet.max-wager-amount", "9999.99");
        },
        "max-wager-amount must be <= the global casino.wallet ceiling");
  }

  @Test
  @DisplayName("enabled client rate budgets must be explicit and within 60 (slot) / 120 (football)")
  void clientRatesRejected() {
    for (String op : new String[] {"wager", "payout", "lookup", "refund"}) {
      assertInternalRejected(
          e -> e.setProperty(SLOT + op + "-rate-limit-per-minute", "61"),
          "clients.slot-engine." + op + "-rate-limit-per-minute must be in [1, 60]");
      assertInternalRejected(
          e -> e.setProperty(FOOTBALL + op + "-rate-limit-per-minute", "121"),
          "clients.virtual-football." + op + "-rate-limit-per-minute must be in [1, 120]");
      assertInternalRejected(
          e -> e.setProperty(SLOT + op + "-rate-limit-per-minute", "0"),
          "clients.slot-engine." + op + "-rate-limit-per-minute");
      assertInternalRejected(
          e -> e.setProperty(FOOTBALL + op + "-rate-limit-per-minute", "0"),
          "clients.virtual-football." + op + "-rate-limit-per-minute");
    }
    MockEnvironment exact = validInternalEnabled();
    exact.setProperty(SLOT + "wager-rate-limit-per-minute", "1");
    exact.setProperty(FOOTBALL + "wager-rate-limit-per-minute", "96");
    assertThatCode(() -> UatStartupValidator.validate(exact)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName(
      "enabled client keys must be valid >=2048-bit RSA, distinct, and single expected kid")
  void clientKeysRejected() {
    assertInternalRejected(
        e -> e.setProperty(SLOT + "keys.slot-engine-2026-01", "not-a-pem"),
        "keys.slot-engine-2026-01 must be a valid RSA public key");
    KeyPair weakBits = ServiceJwtTestSupport.generateKeyPair(1024);
    assertInternalRejected(
        e ->
            e.setProperty(
                SLOT + "keys.slot-engine-2026-01", ServiceJwtTestSupport.publicPem(weakBits)),
        "keys.slot-engine-2026-01 must be a valid RSA public key");
    KeyPair weakExponent = ServiceJwtTestSupport.generateWeakExponentKeyPair();
    assertInternalRejected(
        e ->
            e.setProperty(
                FOOTBALL + "keys.virtual-football-2026-01",
                ServiceJwtTestSupport.publicPem(weakExponent)),
        "must be a valid RSA public key");
    assertInternalRejected(
        e -> e.setProperty(SLOT + "keys.slot-engine-2026-01", PLAYER_PEM),
        "must be distinct from casino.security.jwt.public-key-pem");
    assertInternalRejected(
        e -> e.setProperty(FOOTBALL + "keys.virtual-football-2026-01", SLOT_PEM),
        "must be distinct from other enabled client keys");
    assertInternalRejected(
        e -> {
          clear(e, SLOT + "keys.slot-engine-2026-01");
          e.setProperty(SLOT + "keys.slot-engine-other", SLOT_PEM);
        },
        "keys must contain only the single UAT kid");
    assertInternalRejected(
        e -> e.setProperty(SLOT + "keys.slot-engine-extra", FOOTBALL_PEM),
        "keys must contain only the single UAT kid");
  }

  @Test
  @DisplayName("player JWT public key must be valid RSA when internal services are enabled in uat")
  void invalidPlayerKeyRejected() {
    assertInternalRejected(
        e -> e.setProperty("casino.security.jwt.public-key-pem", "not-a-pem"),
        "casino.security.jwt.public-key-pem must be a valid RSA public key");
  }

  @Test
  @DisplayName("bare uat environment fails closed naming properties, never values")
  void bareEnvironmentReportsAllViolations() {
    MockEnvironment bare = new MockEnvironment();
    bare.setActiveProfiles("uat");
    assertThatThrownBy(() -> UatStartupValidator.validate(bare))
        .hasMessageContaining("internal-services.clients")
        .hasMessageContaining("internal-services.audience")
        .hasMessageContaining("PEM")
        .hasMessageContaining("jwt.issuer")
        .hasMessageContaining("jwt.audience")
        .hasMessageContaining("pepper")
        .hasMessageContaining("allowed-origins")
        .hasMessageContaining("datasource.url");
  }
}
