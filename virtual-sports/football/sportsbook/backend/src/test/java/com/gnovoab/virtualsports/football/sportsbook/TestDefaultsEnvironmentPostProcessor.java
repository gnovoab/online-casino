package com.gnovoab.virtualsports.football.sportsbook;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Test-only defaults: generates an ephemeral Service JWT RSA key at test runtime (no private key is
 * committed) and disables schedulers/Kafka listener auto-start unless a test overrides them.
 */
public class TestDefaultsEnvironmentPostProcessor implements EnvironmentPostProcessor {

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    String key = environment.getProperty("football.wallet.service-jwt.private-key");
    if ((key == null || key.isBlank()) && !explicitlyOverridden(environment)) {
      Map<String, Object> keySource = new HashMap<>();
      keySource.put("football.wallet.service-jwt.private-key", generatePrivateKeyBase64());
      environment
          .getPropertySources()
          .addFirst(new MapPropertySource("testRsaServiceKey", keySource));
    }
    Map<String, Object> defaults = new HashMap<>();
    if (environment.getProperty("football.workers.enabled") == null) {
      defaults.put("football.workers.enabled", "false");
    }
    if (environment.getProperty("football.feed.consumer-auto-startup") == null) {
      defaults.put("football.feed.consumer-auto-startup", "false");
    }
    if (environment.getProperty("football.security.allow-insecure-http") == null) {
      defaults.put("football.security.allow-insecure-http", "true");
    }
    if (!defaults.isEmpty()) {
      environment
          .getPropertySources()
          .addLast(new MapPropertySource("sportsbookTestDefaults", defaults));
    }
  }

  private static boolean explicitlyOverridden(ConfigurableEnvironment environment) {
    String propertyName = "football.wallet.service-jwt.private-key";
    for (org.springframework.core.env.PropertySource<?> source : environment.getPropertySources()) {
      String name = source.getName();
      if (name.contains("application.yml")
          || name.contains("application-dev.yml")
          || name.contains("testRsaServiceKey")
          || name.contains("sportsbookTestDefaults")) {
        continue;
      }
      if (source instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable
          && enumerable.containsProperty(propertyName)) {
        return true;
      }
    }
    return false;
  }

  private static String generatePrivateKeyBase64() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      KeyPair pair = generator.generateKeyPair();
      return Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("RSA unavailable", ex);
    }
  }
}
