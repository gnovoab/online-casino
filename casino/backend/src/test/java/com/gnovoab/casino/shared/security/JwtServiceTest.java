package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JwtService Unit Tests")
class JwtServiceTest {

  private static final Clock CLOCK = Clock.systemUTC();

  @Test
  @DisplayName("refuses to start without configured RSA keys unless ephemeral keys are allowed")
  void missingKeysRejectedOutsideDev() {
    JwtProperties props = new JwtProperties(null, null, 0, 0, "", "", false, null);

    assertThatThrownBy(() -> new JwtService(props, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("required outside the dev profile");
  }

  @Test
  @DisplayName("issues and verifies an RS256 access token with dev ephemeral keys")
  void ephemeralKeysRoundTrip() {
    JwtProperties props = new JwtProperties(null, null, 0, 0, null, null, true, null);
    JwtService service = new JwtService(props, CLOCK);
    UUID playerId = UUID.randomUUID();

    String token = service.issueAccessToken(playerId, "lucky_player");

    assertThat(service.verifyAccessToken(token))
        .contains(new AuthenticatedPlayer(playerId, "lucky_player"));
  }

  @Test
  @DisplayName("rejects a token signed by a different key pair")
  void tokenFromAnotherInstanceIsRejected() {
    JwtProperties props = new JwtProperties(null, null, 0, 0, null, null, true, null);
    String foreign = new JwtService(props, CLOCK).issueAccessToken(UUID.randomUUID(), "other");
    JwtService verifier = new JwtService(props, CLOCK);

    assertThat(verifier.verifyAccessToken(foreign)).isEmpty();
  }
}
