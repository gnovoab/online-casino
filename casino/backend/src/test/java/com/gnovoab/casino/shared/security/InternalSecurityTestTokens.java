package com.gnovoab.casino.shared.security;

import java.security.KeyPair;
import java.time.Instant;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Shared test key/token helper for internal service integration tests. */
final class InternalSecurityTestTokens {

  static final KeyPair SERVICE_KEY = ServiceJwtTestSupport.generateKeyPair();
  static final String KID = "slot-engine-2026-01";
  static final String ISSUER = "slot-engine";

  private InternalSecurityTestTokens() {}

  static String servicePublicPem() {
    return ServiceJwtTestSupport.publicPem(SERVICE_KEY);
  }

  static void registerTestKey(DynamicPropertyRegistry registry) {
    registry.add(
        "casino.security.internal-services.clients.slot-engine.keys.slot-engine-2026-01",
        InternalSecurityTestTokens::servicePublicPem);
  }

  static String validServiceToken() {
    return ServiceJwtTestSupport.signServiceToken(
        SERVICE_KEY, KID, ISSUER, Instant.now().getEpochSecond(), null);
  }
}
