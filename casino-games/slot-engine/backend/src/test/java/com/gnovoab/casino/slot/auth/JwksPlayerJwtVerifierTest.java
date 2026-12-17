package com.gnovoab.casino.slot.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JwksPlayerJwtVerifier — stateless RS256 verification rules")
class JwksPlayerJwtVerifierTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final String ISSUER = RsaTestSupport.DEFAULT_ISSUER;
  private static final String AUDIENCE = RsaTestSupport.DEFAULT_AUDIENCE;
  private static final String KID = RsaTestSupport.DEFAULT_KID;

  private final KeyPair keyPair = RsaTestSupport.sharedKeyPair();
  private final PrivateKey privateKey = keyPair.getPrivate();
  private final MutableClock clock = new MutableClock(T0);
  private final UUID playerId = UUID.randomUUID();

  private JwksPlayerJwtVerifier verifier(JwksFetcher fetcher) {
    JwksCache cache =
        new JwksCache(
            fetcher,
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            new SlotMetrics(new SimpleMeterRegistry()));
    return new JwksPlayerJwtVerifier(cache, clock, ISSUER, AUDIENCE, 8_192);
  }

  private JwksPlayerJwtVerifier healthyVerifier() {
    return verifier(etag ->
        new JwksFetchResult.Found(
            Map.of(KID, (java.security.interfaces.RSAPublicKey) keyPair.getPublic()),
            "\"e1\"",
            300L));
  }

  private String validToken() {
    return RsaTestSupport.token(
        privateKey, KID, ISSUER, AUDIENCE, playerId.toString(), T0.getEpochSecond() + 900, null);
  }

  @Test
  @DisplayName("Accepts a valid token and extracts the UUID sub as the player principal")
  void validTokenVerified() {
    PlayerVerificationResult result = healthyVerifier().verify(validToken());
    assertThat(result).isInstanceOf(PlayerVerificationResult.Verified.class);
    assertThat(((PlayerVerificationResult.Verified) result).principal().playerId())
        .isEqualTo(playerId);
  }

  @Test
  @DisplayName("Accepts nbf in the past and exp exactly one second ahead")
  void boundaryTimes() {
    String token =
        RsaTestSupport.token(
            privateKey,
            KID,
            ISSUER,
            AUDIENCE,
            playerId.toString(),
            T0.getEpochSecond() + 1,
            T0.getEpochSecond());
    assertThat(healthyVerifier().verify(token))
        .isInstanceOf(PlayerVerificationResult.Verified.class);
  }

  @Test
  @DisplayName("Unknown kid returns Rejected; unavailable JWKS returns Unavailable")
  void unknownKidAndUnavailable() {
    String unknownKid =
        RsaTestSupport.token(
            privateKey,
            "other-kid",
            ISSUER,
            AUDIENCE,
            playerId.toString(),
            T0.getEpochSecond() + 900,
            null);
    // Cold fetch populates KID; unknown kid within cooldown -> Rejected (no second fetch).
    assertThat(healthyVerifier().verify(unknownKid))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);

    JwksPlayerJwtVerifier unavailable = verifier(etag -> JwksFetchResult.Failure.INSTANCE);
    assertThat(unavailable.verify(validToken()))
        .isInstanceOf(PlayerVerificationResult.Unavailable.class);
  }

  @Test
  @DisplayName("Rejects malformed compact JWS envelopes and headers")
  void rejectsMalformedEnvelopeAndHeader() {
    JwksPlayerJwtVerifier verifier = healthyVerifier();
    String valid = validToken();
    assertThat(verifier.verify("")).isInstanceOf(PlayerVerificationResult.Rejected.class);
    assertThat(verifier.verify("a".repeat(9_000)))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);
    assertThat(verifier.verify(valid + "+")).isInstanceOf(PlayerVerificationResult.Rejected.class);
    assertThat(verifier.verify("onlyonepart"))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);
    assertThat(verifier.verify(".payload.sig"))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);
    assertThat(verifier.verify("header..sig"))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);
    assertThat(verifier.verify("header.payload.sig.extra"))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);

    assertRejected(verifier, signRaw("[]", "{}"));
    assertRejected(verifier, signRaw("{", "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("RS256", "JWT", KID) + "{}", "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("RS256", "JWT", KID), "{}") + "!");
    assertRejected(
        verifier,
        signRaw(
            "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + KID + "\",\"crit\":[\"exp\"]}",
            "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("HS256", "JWT", KID), "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson(null, "JWT", KID), "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("RS256", "JWT", null), "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("RS256", "at+jwt", KID), "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("RS256", null, KID), "{}"));
    assertRejected(verifier, signRaw("{\"alg\":1,\"typ\":\"JWT\",\"kid\":\"" + KID + "\"}", "{}"));
    assertRejected(
        verifier, signRaw("{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"bad kid\"}", "{}"));
    assertRejected(
        verifier,
        signRaw("{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + KID + "\",\"kid\":\"x\"}", "{}"));
    assertRejected(verifier, signRaw("{\"alg\":\"RS256\",\"typ\":\"JWT\"", "{}"));
    assertRejected(verifier, signRaw("{\"alg\":\"RS256\"}", "{}"));
    assertRejected(verifier, signRaw("{\"alg\":{\"x\":1},\"typ\":\"JWT\",\"kid\":\"k\"}", "{}"));
    assertRejected(verifier, signRaw("{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"  \"}", "{}"));
    assertRejected(verifier, signRaw(RsaTestSupport.headerJson("RS256", "JWT", KID), "{}") + "x");
    assertRejected(
        verifier,
        RsaTestSupport.encodeJson("not-object") + "." + RsaTestSupport.encodeJson("{}") + ".sig");
    assertRejected(
        verifier,
        RsaTestSupport.encodeJson(Map.of("alg", "RS256", "typ", "JWT", "kid", KID, "x", 1))
            + ".not-enough");
  }

  private String signRaw(String headerJson, String payloadJson) {
    return RsaTestSupport.signRaw(privateKey, headerJson, payloadJson);
  }

  private static void assertRejected(JwksPlayerJwtVerifier verifier, String token) {
    assertThat(verifier.verify(token))
        .as("token %s", token)
        .isInstanceOf(PlayerVerificationResult.Rejected.class);
  }

  @Test
  @DisplayName("Rejects invalid signatures and malformed payload segments")
  void rejectsInvalidSignatureAndPayload() {
    JwksPlayerJwtVerifier verifier = healthyVerifier();
    String header = RsaTestSupport.encodeJson(Map.of("alg", "RS256", "typ", "JWT", "kid", KID));
    String payload =
        RsaTestSupport.encodeJson(
            Map.of(
                "iss",
                ISSUER,
                "aud",
                AUDIENCE,
                "sub",
                playerId.toString(),
                "exp",
                T0.getEpochSecond() + 900));
    assertThat(verifier.verify(header + "." + payload + ".AQAB"))
        .isInstanceOf(PlayerVerificationResult.Rejected.class);

    KeyPair other = RsaTestSupport.generateKeyPair(2048);
    String wrongKeyToken =
        RsaTestSupport.token(
            other.getPrivate(),
            KID,
            ISSUER,
            AUDIENCE,
            playerId.toString(),
            T0.getEpochSecond() + 900,
            null);
    assertRejected(verifier, wrongKeyToken);
    // payload not JSON object / malformed / trailing
    assertRejected(verifier, signRaw(RsaTestSupport.defaultHeaderJson(), "[]"));
    assertRejected(verifier, signRaw(RsaTestSupport.defaultHeaderJson(), "{"));
    assertRejected(verifier, signRaw(RsaTestSupport.defaultHeaderJson(), "{} {}"));
    assertRejected(verifier, signRaw(RsaTestSupport.defaultHeaderJson(), "{\"iss\":\"\""));
    // invalid base64url payload/signature decode path
    assertRejected(verifier, header + ".a." + "sig");
  }

  @Test
  @DisplayName("Rejects wrong issuer/audience/subject and time claims with zero leeway")
  void rejectsInvalidClaims() {
    JwksPlayerJwtVerifier verifier = healthyVerifier();
    String header = RsaTestSupport.defaultHeaderJson();
    long future = T0.getEpochSecond() + 900;

    assertRejected(
        verifier,
        signRaw(
            header,
            RsaTestSupport.claimsJson("other", AUDIENCE, playerId.toString(), future, null)));
    assertRejected(
        verifier,
        signRaw(
            header, RsaTestSupport.claimsJson(null, AUDIENCE, playerId.toString(), future, null)));
    assertRejected(
        verifier,
        signRaw(
            header, RsaTestSupport.claimsJson(ISSUER, "other", playerId.toString(), future, null)));
    assertRejected(
        verifier,
        signRaw(
            header, RsaTestSupport.claimsJson(ISSUER, null, playerId.toString(), future, null)));
    assertRejected(
        verifier, signRaw(header, RsaTestSupport.claimsJson(ISSUER, AUDIENCE, null, future, null)));
    assertRejected(
        verifier,
        signRaw(header, RsaTestSupport.claimsJson(ISSUER, AUDIENCE, "not-a-uuid", future, null)));
    assertRejected(
        verifier,
        signRaw(
            header, RsaTestSupport.claimsJson(ISSUER, AUDIENCE, playerId.toString(), null, null)));
    // expired at exact boundary
    assertRejected(
        verifier,
        signRaw(
            header,
            RsaTestSupport.claimsJson(
                ISSUER, AUDIENCE, playerId.toString(), T0.getEpochSecond(), null)));
    assertRejected(
        verifier,
        signRaw(
            header,
            RsaTestSupport.claimsJson(
                ISSUER, AUDIENCE, playerId.toString(), T0.getEpochSecond() - 1, null)));
    // nbf in the future
    assertRejected(
        verifier,
        signRaw(
            header,
            RsaTestSupport.claimsJson(
                ISSUER, AUDIENCE, playerId.toString(), future, T0.getEpochSecond() + 1)));

    // wrong JSON types for known claims
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":1,\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":"
                + future
                + "}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":[\""
                + AUDIENCE
                + "\"],\"sub\":\""
                + playerId
                + "\",\"exp\":"
                + future
                + "}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":1,\"exp\":"
                + future
                + "}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":\""
                + future
                + "\"}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":"
                + future
                + ".5}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":"
                + future
                + ",\"nbf\":\"x\"}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":"
                + future
                + ",\"exp\":"
                + future
                + "}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":1e3}"));
    assertRejected(
        verifier,
        signRaw(
            header,
            "{\"iss\":\""
                + ISSUER
                + "\",\"aud\":\""
                + AUDIENCE
                + "\",\"sub\":\""
                + playerId
                + "\",\"exp\":"
                + future
                + ",\"nbf\":"
                + "999999999999999999999999999999"
                + "}"));
  }

  @Test
  @DisplayName("Allows unknown payload claims and rejects number/skip structural errors")
  void unknownClaimsTolerated() {
    JwksPlayerJwtVerifier verifier = healthyVerifier();
    String payload =
        "{\"iss\":\""
            + ISSUER
            + "\",\"aud\":\""
            + AUDIENCE
            + "\",\"sub\":\""
            + playerId
            + "\",\"exp\":"
            + (T0.getEpochSecond() + 900)
            + ",\"iat\":123,\"username\":\"player\",\"jti\":\"x\",\"extra\":{\"n\":[1]}}";
    assertThat(verifier.verify(signRaw(RsaTestSupport.defaultHeaderJson(), payload)))
        .isInstanceOf(PlayerVerificationResult.Verified.class);
    assertRejected(verifier, signRaw(RsaTestSupport.defaultHeaderJson(), "{\"iss\":\"x\""));
    String payloadWithUnknownObject =
        "{\"unknown\":{\"nested\":1},\"iss\":\""
            + ISSUER
            + "\",\"aud\":\""
            + AUDIENCE
            + "\",\"sub\":\""
            + playerId
            + "\",\"exp\":"
            + (T0.getEpochSecond() + 900)
            + "}";
    assertThat(
            verifier.verify(signRaw(RsaTestSupport.defaultHeaderJson(), payloadWithUnknownObject)))
        .isInstanceOf(PlayerVerificationResult.Verified.class);
    assertRejected(
        verifier, signRaw(RsaTestSupport.defaultHeaderJson(), payloadWithUnknownObject + "{}"));
  }

  @Test
  @DisplayName("Constructor validates non-blank issuer/audience and positive max token length")
  void constructorValidation() {
    JwksCache cache =
        new JwksCache(
            etag -> JwksFetchResult.Failure.INSTANCE,
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30),
            new SlotMetrics(new SimpleMeterRegistry()));
    assertThatThrownBy(() -> new JwksPlayerJwtVerifier(cache, clock, " ", AUDIENCE, 100))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new JwksPlayerJwtVerifier(cache, clock, ISSUER, " ", 100))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new JwksPlayerJwtVerifier(cache, clock, ISSUER, AUDIENCE, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
