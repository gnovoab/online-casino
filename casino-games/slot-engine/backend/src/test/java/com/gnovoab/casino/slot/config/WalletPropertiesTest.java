package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import com.gnovoab.casino.slot.walletclient.http.ServiceJwtMinter;
import java.lang.reflect.Method;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("WalletProperties — slot.wallet configuration, bounds & secret redaction")
class WalletPropertiesTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);

  @Configuration
  @EnableConfigurationProperties(WalletProperties.class)
  public static class BindingConfig {}

  private static String privatePem() {
    byte[] der = RsaTestSupport.sharedKeyPair().getPrivate().getEncoded();
    String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----"
        + "BEGIN "
        + "PRIVATE KEY"
        + "-----\n"
        + body
        + "\n-----"
        + "END "
        + "PRIVATE KEY"
        + "-----";
  }

  @Test
  @DisplayName("Defaults are fail-closed and match ADR-SL-07 timeout/retry policy")
  void defaultsAreFailClosedAndAdrAligned() {
    WalletProperties properties = new WalletProperties();
    assertThat(properties.isEnabled()).isFalse();
    assertThat(properties.getBaseUrl()).isEqualTo("http://localhost:8080");
    assertThat(properties.baseUrlUri()).isEqualTo(URI.create("http://localhost:8080"));
    assertThat(properties.getIssuer()).isEqualTo("slot-engine");
    assertThat(properties.getAudience()).isEqualTo("casino-wallet-internal");
    assertThat(properties.getSigningKeyId()).isEqualTo("slot-engine-2026-01");
    assertThat(properties.getJwtTtlSeconds()).isEqualTo(60);
    assertThat(properties.getMaxAttempts()).isEqualTo(4);
    assertThat(properties.getRetryBaseBackoff()).isEqualTo(Duration.ofMillis(200));
    assertThat(properties.getRetryMaxBackoff()).isEqualTo(Duration.ofSeconds(2));
    assertThat(properties.getMaxConcurrentCalls()).isEqualTo(4);
    assertThat(properties.getConnectTimeout()).isEqualTo(Duration.ofSeconds(1));
    assertThat(properties.getWagerReadTimeout()).isEqualTo(Duration.ofSeconds(3));
    assertThat(properties.getPayoutReadTimeout()).isEqualTo(Duration.ofSeconds(6));
    assertThat(properties.getLookupReadTimeout()).isEqualTo(Duration.ofSeconds(6));
    assertThat(properties.toString()).doesNotContain("PRIVATE KEY");
  }

  @Test
  @DisplayName("Secrets have no getters and toString/setters never leak PEM")
  void secretsAreNotExposed() {
    List<String> forbiddenAccessors =
        List.of(
            "getSigningPrivateKeyPem",
            "signingPrivateKeyPem",
            "getSigningPublicKeyPem",
            "signingPublicKeyPem");
    for (Method method : WalletProperties.class.getMethods()) {
      assertThat(method.getName()).isNotIn(forbiddenAccessors);
    }
    WalletProperties properties = new WalletProperties();
    String secret = "sensitive-pem-value";
    properties.setSigningPrivateKeyPem(secret);
    properties.setSigningPublicKeyPem(secret);
    assertThat(properties.toString()).doesNotContain(secret).contains("<redacted>");
    properties.setSigningPrivateKeyPem(null);
    properties.setSigningPublicKeyPem(null);
    assertThatThrownBy(() -> properties.toServiceJwtMinter(CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("signing-private-key-pem");
    assertThat(properties.toString()).doesNotContain("null");
  }

  @Test
  @DisplayName("Base URL rejects unsafe schemes/hosts/components and allows loopback or https")
  void baseUrlValidation() {
    WalletProperties properties = new WalletProperties();
    List<String> valid =
        List.of(
            "http://localhost:8080",
            "http://127.0.0.1:8080",
            "http://[::1]:8080",
            "https://casino.example:8443");
    for (String value : valid) {
      properties.setBaseUrl(value);
      assertThat(properties.baseUrlUri()).isEqualTo(URI.create(value));
    }
    List<String> invalid =
        List.of(
            "",
            "not-a-url",
            "ftp://casino:8080",
            "http://casino:8080",
            "https://user:pass@casino:8443",
            "https://casino:8443?x=1",
            "https://casino:8443#frag");
    for (String value : invalid) {
      properties.setBaseUrl(value);
      assertThatThrownBy(properties::baseUrlUri)
          .as("baseUrl %s", value)
          .isInstanceOf(IllegalStateException.class);
    }
    properties.setBaseUrl("https://casino.example:8443");
    assertThat(properties.getBaseUrl()).isEqualTo("https://casino.example:8443");
    properties.setBaseUrl("   ");
    assertThatThrownBy(properties::baseUrlUri).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("HTTPS is required except loopback HTTP in non-prod profiles")
  void httpsPolicy() {
    WalletProperties properties = new WalletProperties();
    MockEnvironment prod = new MockEnvironment();
    assertThatThrownBy(() -> properties.validateEnabledConfiguration(prod))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("https");
    MockEnvironment dev = new MockEnvironment();
    dev.setActiveProfiles("dev");
    properties.validateEnabledConfiguration(dev);
    MockEnvironment test = new MockEnvironment();
    test.setActiveProfiles("test");
    properties.validateEnabledConfiguration(test);

    properties.setBaseUrl("https://casino.example:8443");
    properties.validateEnabledConfiguration(prod);
    properties.setBaseUrl("http://casino.example:8080");
    MockEnvironment devProfile = new MockEnvironment();
    devProfile.setActiveProfiles("dev");
    assertThatThrownBy(() -> properties.validateEnabledConfiguration(devProfile))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("https");
  }

  @Test
  @DisplayName("Composition methods validate JWT key/TTL and resilience bounds")
  void compositionValidation() {
    WalletProperties properties = new WalletProperties();
    properties.setSigningPrivateKeyPem(privatePem());
    ServiceJwtMinter minter = properties.toServiceJwtMinter(CLOCK);
    assertThat(minter.kid()).isEqualTo("slot-engine-2026-01");
    assertThat(properties.toWalletResilience(CLOCK).wager()).isNotNull();

    properties.setJwtTtlSeconds(61);
    assertThatThrownBy(() -> properties.toServiceJwtMinter(CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("between 1 and 60");
    properties.setJwtTtlSeconds(60);
    properties.setSigningKeyId("bad kid");
    assertThatThrownBy(() -> properties.toServiceJwtMinter(CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("signing-key-id");
    properties.setSigningKeyId("slot-engine-2026-01");

    properties.setMaxAttempts(0);
    assertThatThrownBy(() -> properties.toWalletResilience(CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max-attempts");
    properties.setMaxAttempts(4);
    properties.setMaxConcurrentCalls(65);
    assertThatThrownBy(() -> properties.toWalletResilience(CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max-concurrent-calls");
    properties.setMaxConcurrentCalls(4);
    properties.setRetryBaseBackoff(Duration.ofSeconds(3));
    properties.setRetryMaxBackoff(Duration.ofSeconds(2));
    assertThatThrownBy(() -> properties.toWalletResilience(CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("backoff");
  }

  @Test
  @DisplayName("Spring binds all slot.wallet properties including write-only secret setter")
  void springBindingSupportsWriteOnlySecretSetter() {
    String pem = privatePem();
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      Map<String, Object> values = new java.util.HashMap<>();
      values.put("slot.wallet.enabled", "true");
      values.put("slot.wallet.base-url", "https://casino.example:8443");
      values.put("slot.wallet.issuer", "slot-engine");
      values.put("slot.wallet.audience", "casino-wallet-internal");
      values.put("slot.wallet.signing-key-id", "slot-key-9");
      values.put("slot.wallet.jwt-ttl-seconds", "30");
      values.put("slot.wallet.signing-private-key-pem", pem);
      values.put("slot.wallet.signing-public-key-pem", "");
      values.put("slot.wallet.max-attempts", "3");
      values.put("slot.wallet.retry-base-backoff", "100ms");
      values.put("slot.wallet.retry-max-backoff", "1s");
      values.put("slot.wallet.max-concurrent-calls", "6");
      values.put("slot.wallet.connect-timeout", "500ms");
      values.put("slot.wallet.wager-read-timeout", "2s");
      values.put("slot.wallet.payout-read-timeout", "4s");
      values.put("slot.wallet.lookup-read-timeout", "5s");
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource("testWallet", values));
      context.register(BindingConfig.class);
      context.refresh();
      WalletProperties properties = context.getBean(WalletProperties.class);
      assertThat(properties.isEnabled()).isTrue();
      assertThat(properties.getBaseUrl()).isEqualTo("https://casino.example:8443");
      assertThat(properties.getSigningKeyId()).isEqualTo("slot-key-9");
      assertThat(properties.getJwtTtlSeconds()).isEqualTo(30);
      assertThat(properties.getMaxAttempts()).isEqualTo(3);
      assertThat(properties.getRetryBaseBackoff()).isEqualTo(Duration.ofMillis(100));
      assertThat(properties.getRetryMaxBackoff()).isEqualTo(Duration.ofSeconds(1));
      assertThat(properties.getMaxConcurrentCalls()).isEqualTo(6);
      assertThat(properties.getConnectTimeout()).isEqualTo(Duration.ofMillis(500));
      assertThat(properties.getWagerReadTimeout()).isEqualTo(Duration.ofSeconds(2));
      assertThat(properties.getPayoutReadTimeout()).isEqualTo(Duration.ofSeconds(4));
      assertThat(properties.getLookupReadTimeout()).isEqualTo(Duration.ofSeconds(5));
      assertThat(properties.toServiceJwtMinter(CLOCK).kid()).isEqualTo("slot-key-9");
      assertThat(properties.toString()).doesNotContain(pem).contains("<redacted>");
    }
  }
}
