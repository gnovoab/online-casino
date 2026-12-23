package com.gnovoab.casino.shared.security;

import java.security.KeyPair;
import java.time.Instant;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Shared test key/token helper for internal service integration tests. */
public final class InternalSecurityTestTokens {

  public static final KeyPair SERVICE_KEY = ServiceJwtTestSupport.generateKeyPair();
  public static final String KID = "slot-engine-2026-01";
  public static final String ISSUER = "slot-engine";

  private InternalSecurityTestTokens() {}

  public static String servicePublicPem() {
    return ServiceJwtTestSupport.publicPem(SERVICE_KEY);
  }

  public static void registerTestKey(DynamicPropertyRegistry registry) {
    registry.add(
        "casino.security.internal-services.clients.slot-engine.keys.slot-engine-2026-01",
        InternalSecurityTestTokens::servicePublicPem);
  }

  public static String validServiceToken() {
    return validServiceToken(Instant.now());
  }

  public static String validServiceToken(Instant now) {
    return ServiceJwtTestSupport.signServiceToken(
        SERVICE_KEY, KID, ISSUER, now.getEpochSecond(), null);
  }

  public static String tokenFor(KeyPair key, String kid, String issuer) {
    return ServiceJwtTestSupport.signServiceToken(
        key, kid, issuer, Instant.now().getEpochSecond(), null);
  }
}
