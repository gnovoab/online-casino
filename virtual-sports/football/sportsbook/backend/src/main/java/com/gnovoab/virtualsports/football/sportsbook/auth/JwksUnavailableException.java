package com.gnovoab.virtualsports.football.sportsbook.auth;

/** Fail-closed 503: no valid cached JWKS key exists and the casino JWKS endpoint is unavailable. */
public class JwksUnavailableException extends RuntimeException {

  public JwksUnavailableException(String reason) {
    super(reason);
  }
}
