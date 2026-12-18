package com.gnovoab.casino.slot.auth;

/** Typed player JWT verification outcome distinguishing rejection (401) from JWKS outage (503). */
public sealed interface PlayerVerificationResult
    permits PlayerVerificationResult.Verified,
        PlayerVerificationResult.Rejected,
        PlayerVerificationResult.Unavailable {

  record Verified(PlayerPrincipal principal) implements PlayerVerificationResult {}

  record Rejected() implements PlayerVerificationResult {
    public static final Rejected INSTANCE = new Rejected();
  }

  record Unavailable() implements PlayerVerificationResult {
    public static final Unavailable INSTANCE = new Unavailable();
  }
}
