package com.gnovoab.virtualsports.football.sportsbook.auth;

/** Fail-closed 401: malformed, expired, wrong-issuer/audience/kid, or invalid signature JWT. */
public class InvalidPlayerTokenException extends RuntimeException {

  public InvalidPlayerTokenException(String reason) {
    super(reason);
  }
}
