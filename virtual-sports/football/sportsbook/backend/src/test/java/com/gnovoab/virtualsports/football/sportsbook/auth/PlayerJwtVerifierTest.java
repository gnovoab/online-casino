package com.gnovoab.virtualsports.football.sportsbook.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.auth.jwks.FetchedJwks;
import com.gnovoab.virtualsports.football.sportsbook.auth.jwks.JwksCache;
import com.gnovoab.virtualsports.football.sportsbook.config.AuthProperties;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import java.net.URI;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class PlayerJwtVerifierTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final KeyPair pair = TestKeys.rsa();
  private PlayerJwtVerifier verifier;

  @BeforeEach
  void setUp() {
    AuthProperties properties =
        new AuthProperties(
            URI.create("http://localhost/jwks"),
            "https://casino.gnovoab.com",
            "casino-api",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            4096,
            Duration.ofSeconds(30));
    Map<String, RSAPublicKey> keys = Map.of("kid-1", (RSAPublicKey) pair.getPublic());
    JwksCache cache =
        new JwksCache(
            etag -> Optional.of(new FetchedJwks(keys, "\"etag\"", Duration.ofSeconds(300), false)),
            clock,
            properties);
    verifier = new PlayerJwtVerifier(cache, properties, clock);
  }

  private Map<String, Object> validClaims() {
    return TestKeys.playerClaims(
        UUID.randomUUID().toString(), clock.instant().getEpochSecond() + 300);
  }

  private String validToken() {
    return TestKeys.sign(pair, "kid-1", null, validClaims());
  }

  @Test
  void acceptsValidToken() {
    UUID sub = UUID.randomUUID();
    String token =
        TestKeys.sign(
            pair,
            "kid-1",
            null,
            TestKeys.playerClaims(sub.toString(), clock.instant().getEpochSecond() + 300));
    PlayerJwtClaims claims = verifier.verify(token);
    assertThat(claims.playerId()).isEqualTo(sub);
    assertThat(claims.jti()).isNotNull();
  }

  @Test
  void acceptsInclusiveExpiryBoundaryAndSkew() {
    long exp = clock.instant().getEpochSecond() - 29;
    String token =
        TestKeys.sign(
            pair, "kid-1", null, TestKeys.playerClaims(UUID.randomUUID().toString(), exp));
    assertThat(verifier.verify(token).playerId()).isNotNull();
  }

  @Test
  void rejectsExpiredToken() {
    long exp = clock.instant().getEpochSecond() - 30;
    String token =
        TestKeys.sign(
            pair, "kid-1", null, TestKeys.playerClaims(UUID.randomUUID().toString(), exp));
    assertThatThrownBy(() -> verifier.verify(token))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void rejectsMalformedTokens() {
    for (String bad : List.of("", "a", "a.b", "a.b.c.d", ".b.c", "a..c", "a.b.", "!!!.@@@.###")) {
      assertThatThrownBy(() -> verifier.verify(bad))
          .isInstanceOf(InvalidPlayerTokenException.class);
    }
    assertThatThrownBy(() -> verifier.verify("a b.c.d"))
        .isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(() -> verifier.verify("x".repeat(5000)))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void rejectsNonJsonAndNonObjectParts() {
    String header =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("not-json".getBytes());
    assertThatThrownBy(() -> verifier.verify(header + ".e30.sig"))
        .isInstanceOf(InvalidPlayerTokenException.class);
    String arr = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("[]".getBytes());
    assertThatThrownBy(() -> verifier.verify(arr + ".e30.sig"))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void rejectsHeaderViolations() {
    Map<String, Object> claims = validClaims();
    assertThatThrownBy(
            () -> verifier.verify(TestKeys.sign(pair, "kid-1", Map.of("alg", "none"), claims)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(
            () -> verifier.verify(TestKeys.sign(pair, "kid-1", Map.of("typ", "JWT2"), claims)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(() ->
            verifier.verify(TestKeys.sign(pair, "kid-1", Map.of("crit", List.of("exp")), claims)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "", null, claims)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(
            () -> verifier.verify(TestKeys.sign(pair, "kid-1", Map.of("alg", 1), claims)))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void rejectsInvalidSignature() {
    KeyPair other = TestKeys.rsa();
    String token = TestKeys.sign(other, "kid-1", null, validClaims());
    assertThatThrownBy(() -> verifier.verify(token))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void rejectsUnknownKidWithBoundedRefresh() {
    List<String> requestedEtags = new ArrayList<>();
    AuthProperties properties =
        new AuthProperties(
            URI.create("http://localhost/jwks"),
            "https://casino.gnovoab.com",
            "casino-api",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            4096,
            Duration.ofSeconds(30));
    Map<String, RSAPublicKey> keys = Map.of("kid-1", (RSAPublicKey) pair.getPublic());
    int[] calls = {0};
    JwksCache cache =
        new JwksCache(
            etag -> {
              calls[0]++;
              requestedEtags.add(etag);
              return Optional.of(new FetchedJwks(keys, "\"e1\"", Duration.ofSeconds(300), false));
            },
            clock,
            properties);
    PlayerJwtVerifier local = new PlayerJwtVerifier(cache, properties, clock);
    String token = TestKeys.sign(pair, "unknown-kid", null, validClaims());
    assertThatThrownBy(() -> local.verify(token)).isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(() -> local.verify(token)).isInstanceOf(InvalidPlayerTokenException.class);
    assertThat(calls[0]).isEqualTo(1);
    clock.advance(Duration.ofSeconds(31));
    assertThatThrownBy(() -> local.verify(token)).isInstanceOf(InvalidPlayerTokenException.class);
    assertThat(calls[0]).isEqualTo(2);
    assertThat(requestedEtags).containsExactly(null, "\"e1\"");
  }

  @Test
  void rejectsClaimViolations() {
    long now = clock.instant().getEpochSecond();
    assertInvalid(mutate("iss", "other"));
    assertInvalid(mutate("aud", "casino-wallet-internal"));
    assertInvalid(mutate("aud", List.of("casino-api")));
    assertInvalid(mutate("sub", "not-a-uuid"));
    assertInvalid(mutate("sub", 42));
    assertInvalid(mutate("exp", "soon"));
    assertInvalid(mutate("exp", 1.5));
    Map<String, Object> noExp = validClaims();
    noExp.remove("exp");
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, noExp)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> nbf = validClaims();
    nbf.put("nbf", now + 31);
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, nbf)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> nbfBad = validClaims();
    nbfBad.put("nbf", "later");
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, nbfBad)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> iatFuture = validClaims();
    iatFuture.put("iat", now + 60);
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, iatFuture)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> iatBad = validClaims();
    iatBad.put("iat", 1.5);
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, iatBad)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> expBeforeIat = validClaims();
    expBeforeIat.put("iat", now + 100);
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, expBeforeIat)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> jtiBad = validClaims();
    jtiBad.put("jti", 5);
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, jtiBad)))
        .isInstanceOf(InvalidPlayerTokenException.class);
    Map<String, Object> noJti = validClaims();
    noJti.remove("jti");
    assertThat(verifier.verify(TestKeys.sign(pair, "kid-1", null, noJti)).jti()).isNull();
    Map<String, Object> noIat = validClaims();
    noIat.remove("iat");
    assertThat(verifier.verify(TestKeys.sign(pair, "kid-1", null, noIat)).playerId()).isNotNull();
  }

  @Test
  void rejectsDuplicateJsonClaims() {
    String header =
        java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"RS256\",\"kid\":\"kid-1\",\"alg\":\"RS256\"}".getBytes());
    String payload =
        java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                ("{\"iss\":\"https://casino.gnovoab.com\",\"iss\":\"x\",\"aud\":\"casino-api\",\"sub\":\""
                        + UUID.randomUUID()
                        + "\",\"exp\":"
                        + (clock.instant().getEpochSecond() + 300)
                        + "}")
                    .getBytes());
    assertThatThrownBy(() -> verifier.verify(header + "." + payload + ".c2ln"))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void enforcesNbfIatAndTokenByteBoundaries() {
    long now = clock.instant().getEpochSecond();
    assertThat(verifier.verify(TestKeys.sign(pair, "kid-1", null, validClaims())).playerId())
        .isNotNull();
    Map<String, Object> nbfBoundary = validClaims();
    nbfBoundary.put("nbf", now + 30);
    assertThat(verifier.verify(TestKeys.sign(pair, "kid-1", null, nbfBoundary)).playerId())
        .isNotNull();
    Map<String, Object> nbfTooFuture = validClaims();
    nbfTooFuture.put("nbf", now + 31);
    assertInvalid(nbfTooFuture);
    Map<String, Object> iatBoundary = validClaims();
    iatBoundary.put("iat", now + 30);
    assertThat(verifier.verify(TestKeys.sign(pair, "kid-1", null, iatBoundary)).playerId())
        .isNotNull();
    Map<String, Object> iatTooFuture = validClaims();
    iatTooFuture.put("iat", now + 31);
    assertInvalid(iatTooFuture);
    Map<String, Object> expEqualsIat = validClaims();
    expEqualsIat.put("exp", now + 10);
    expEqualsIat.put("iat", now + 10);
    assertInvalid(expEqualsIat);
  }

  @Test
  void enforcesConfiguredTokenByteLimitExactly() {
    String token = validToken();
    AuthProperties exact =
        new AuthProperties(
            URI.create("http://localhost/jwks"),
            "https://casino.gnovoab.com",
            "casino-api",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            token.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
            Duration.ofSeconds(30));
    Map<String, RSAPublicKey> keys = Map.of("kid-1", (RSAPublicKey) pair.getPublic());
    JwksCache cache =
        new JwksCache(
            etag -> Optional.of(new FetchedJwks(keys, "e", Duration.ofSeconds(300), false)),
            clock,
            exact);
    assertThat(new PlayerJwtVerifier(cache, exact, clock).verify(token).playerId()).isNotNull();
    AuthProperties tooSmall =
        new AuthProperties(
            URI.create("http://localhost/jwks"),
            "https://casino.gnovoab.com",
            "casino-api",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            token.getBytes(java.nio.charset.StandardCharsets.UTF_8).length - 1,
            Duration.ofSeconds(30));
    JwksCache cache2 =
        new JwksCache(
            etag -> Optional.of(new FetchedJwks(keys, "e", Duration.ofSeconds(300), false)),
            clock,
            tooSmall);
    assertThatThrownBy(() -> new PlayerJwtVerifier(cache2, tooSmall, clock).verify(token))
        .isInstanceOf(InvalidPlayerTokenException.class);
    assertThatThrownBy(() -> new PlayerJwtVerifier(cache2, tooSmall, clock).verify(""))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }

  @Test
  void propagatesJwksUnavailable() {
    AuthProperties properties =
        new AuthProperties(
            URI.create("http://localhost/jwks"),
            "https://casino.gnovoab.com",
            "casino-api",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            4096,
            Duration.ofSeconds(30));
    JwksCache cache = new JwksCache(etag -> Optional.empty(), clock, properties);
    PlayerJwtVerifier local = new PlayerJwtVerifier(cache, properties, clock);
    assertThatThrownBy(() -> local.verify(validToken()))
        .isInstanceOf(JwksUnavailableException.class);
  }

  private Map<String, Object> mutate(String key, Object value) {
    Map<String, Object> claims = validClaims();
    claims.put(key, value);
    return claims;
  }

  private void assertInvalid(Map<String, Object> claims) {
    assertThatThrownBy(() -> verifier.verify(TestKeys.sign(pair, "kid-1", null, claims)))
        .isInstanceOf(InvalidPlayerTokenException.class);
  }
}
