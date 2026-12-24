package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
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

  @Test
  @DisplayName("enabled internal services (explicit or by default) are rejected")
  void internalServicesRejected() {
    assertRejected(
        e -> e.setProperty("casino.security.internal-services.enabled", "true"),
        "internal-services.enabled");
    MockEnvironment bare = new MockEnvironment();
    bare.setActiveProfiles("uat");
    assertThatThrownBy(() -> UatStartupValidator.validate(bare))
        .hasMessageContaining("internal-services.enabled")
        .hasMessageContaining("PEM")
        .hasMessageContaining("jwt.issuer")
        .hasMessageContaining("jwt.audience")
        .hasMessageContaining("pepper")
        .hasMessageContaining("allowed-origins")
        .hasMessageContaining("datasource.url");
  }
}
