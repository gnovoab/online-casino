package com.gnovoab.casino.slot.auth;

/** Stateless player JWT verifier port (ADR-SL-10). */
@FunctionalInterface
public interface PlayerJwtVerifier {

  PlayerVerificationResult verify(String token);
}
