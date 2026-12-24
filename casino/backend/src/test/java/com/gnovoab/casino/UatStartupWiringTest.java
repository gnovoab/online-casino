package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

@DisplayName("UAT validator is registered and fails real startup before any bean exists (R-PROF-1)")
class UatStartupWiringTest {

  @Test
  @DisplayName("uat + dev aborts SpringApplication.run through the spring.factories listener")
  void uatWithDevAbortsStartup() {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(CasinoApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("uat", "dev")
                .run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("dev profile");
  }

  @Test
  @DisplayName("uat with no environment variables supplied aborts startup")
  void uatWithoutEnvironmentAbortsStartup() {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(CasinoApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("uat")
                .properties("DB_URL=jdbc:postgresql://localhost/casino")
                .run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("datasource.url");
  }

  private static String playerPublicPem() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair playerPair = generator.generateKeyPair();
    return "-----BEGIN PUBLIC KEY-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(playerPair.getPublic().getEncoded())
        + "\n-----END PUBLIC KEY-----";
  }

  private static String[] validUatEnvironment(String publicPem, String... extras) {
    String[] base = {
      "DB_URL=jdbc:postgresql://ep-uat-test.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
      "CASINO_ALLOWED_ORIGIN=https://uat.example.test",
      "CASINO_UAT_JWT_ISSUER=https://uat-issuer.example.test",
      "CASINO_UAT_JWT_AUDIENCE=casino-uat-api",
      "IDENTITY_HASH_PEPPER=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "JWT_PRIVATE_KEY_PEM=test-private-placeholder",
      "JWT_PUBLIC_KEY_PEM=" + publicPem
    };
    String[] merged = Arrays.copyOf(base, base.length + extras.length);
    System.arraycopy(extras, 0, merged, base.length, extras.length);
    return merged;
  }

  @Test
  @DisplayName("uat with enabled client and malformed key aborts real startup fail-closed")
  void uatWithEnabledClientMalformedKeyAbortsStartup() throws Exception {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(CasinoApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("uat")
                .properties(
                    validUatEnvironment(
                        playerPublicPem(), "VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM=not-a-pem"))
                .run(
                    "--casino.security.internal-services.enabled=true",
                    "--casino.security.internal-services.clients.slot-engine.enabled=false",
                    "--casino.security.internal-services.clients.virtual-football.enabled=true"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("clients.virtual-football.keys.virtual-football-2026-01");
  }

  @Test
  @DisplayName("uat with global internal services and unknown client aborts startup")
  void uatWithUnknownClientAbortsStartup() throws Exception {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(CasinoApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("uat")
                .properties(validUatEnvironment(playerPublicPem()))
                .run(
                    "--casino.security.internal-services.enabled=true",
                    "--casino.security.internal-services.clients.slot-engine.enabled=false",
                    "--casino.security.internal-services.clients.virtual-football.enabled=false",
                    "--casino.security.internal-services.clients.other-service.enabled=false"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("unknown client");
  }
}
