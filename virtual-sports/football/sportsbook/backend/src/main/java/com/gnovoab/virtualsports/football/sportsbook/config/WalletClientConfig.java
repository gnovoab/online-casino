package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.shared.OutboundHttpSecurity;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.HttpWalletClient;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.ServiceJwtMinter;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.Sleeper;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.ThreadSleeper;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletPacerRegistry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletResilienceRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import tools.jackson.databind.json.JsonMapper;

/** Outbound casino wallet client wiring with fail-fast Service JWT signing key validation. */
@Configuration
public class WalletClientConfig {

  @Bean
  public Sleeper walletSleeper() {
    return new ThreadSleeper();
  }

  @Bean
  public WalletPacerRegistry walletPacerRegistry(WalletProperties properties, Clock clock) {
    return new WalletPacerRegistry(properties, clock);
  }

  @Bean
  public WalletResilienceRegistry walletResilienceRegistry(
      WalletProperties properties, Sleeper sleeper, Clock clock, MeterRegistry meterRegistry) {
    return new WalletResilienceRegistry(properties, sleeper, clock, meterRegistry);
  }

  @Bean
  public ServiceJwtMinter serviceJwtMinter(
      WalletProperties properties, Clock clock, JsonMapper jsonMapper, Environment environment) {
    WalletProperties.ServiceJwt jwt = properties.serviceJwt();
    RSAPrivateKey privateKey;
    if (jwt.privateKey().isBlank()) {
      if (!environment.acceptsProfiles(Profiles.of("dev"))) {
        throw new IllegalStateException(
            "football.wallet.service-jwt.private-key must be configured outside dev");
      }
      privateKey = generateEphemeralDevKey();
    } else {
      privateKey = ServiceJwtMinter.parsePrivateKey(jwt.privateKey());
    }
    return new ServiceJwtMinter(privateKey, jwt, clock, jsonMapper);
  }

  @Bean
  public HttpWalletClient httpWalletClient(
      WalletProperties properties,
      ServiceJwtMinter serviceJwtMinter,
      WalletPacerRegistry pacerRegistry,
      WalletResilienceRegistry resilienceRegistry,
      JsonMapper jsonMapper,
      Environment environment) {
    OutboundHttpSecurity.requireHttps(
        properties.baseUrl(), "football.wallet.base-url", environment);
    return HttpWalletClient.create(
        properties, serviceJwtMinter, pacerRegistry, resilienceRegistry, jsonMapper);
  }

  private static RSAPrivateKey generateEphemeralDevKey() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      KeyPair pair = generator.generateKeyPair();
      return (RSAPrivateKey) pair.getPrivate();
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("RSA key generation unavailable", ex);
    }
  }
}
