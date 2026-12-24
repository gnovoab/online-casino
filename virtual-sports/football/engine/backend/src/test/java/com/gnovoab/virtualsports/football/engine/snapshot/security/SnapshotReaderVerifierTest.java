package com.gnovoab.virtualsports.football.engine.snapshot.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderVerifier.Status;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderVerifier.VerificationResult;
import com.gnovoab.virtualsports.football.engine.testsupport.JwtTestSupport;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.security.KeyPair;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("SnapshotReaderVerifier — strict per-reader RS256 Service JWT verification")
class SnapshotReaderVerifierTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final long NOW_EPOCH = NOW.getEpochSecond();
  private static final String READER = "virtual-football-sportsbook";
  private static final String AUDIENCE = "virtual-football-engine-snapshot";
  private static final KeyPair KEYS = JwtTestSupport.rsaKeyPair();
  private static final KeyPair OTHER_KEYS = JwtTestSupport.rsaKeyPair();
  private static final String KID = "reader-key-1";

  private final MutableClock clock = new MutableClock(NOW);

  private SnapshotReaderVerifier verifier() {
    return verifier(true, JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()), 60);
  }

  private SnapshotReaderVerifier verifier(boolean readerEnabled, String keysJson, long maxTtl) {
    SnapshotProperties properties =
        new SnapshotProperties(
            true,
            AUDIENCE,
            maxTtl,
            120,
            0,
            Map.of(READER, new SnapshotProperties.Reader(readerEnabled, keysJson)));
    return new SnapshotReaderVerifier(properties, clock);
  }

  private SnapshotReaderVerifier verifierWithSkew(long skewSeconds) {
    SnapshotProperties properties =
        new SnapshotProperties(
            true,
            AUDIENCE,
            60,
            120,
            skewSeconds,
            Map.of(
                READER,
                new SnapshotProperties.Reader(
                    true, JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()))));
    return new SnapshotReaderVerifier(properties, clock);
  }

  private static Map<String, Object> header() {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", KID);
    return header;
  }

  private static Map<String, Object> claims() {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", READER);
    claims.put("sub", READER);
    claims.put("aud", AUDIENCE);
    claims.put("iat", NOW_EPOCH);
    claims.put("exp", NOW_EPOCH + 60);
    claims.put("jti", UUID.randomUUID().toString());
    claims.put("scope", "SNAPSHOT_READER");
    return claims;
  }

  private static String token(Map<String, Object> header, Map<String, Object> claims) {
    return JwtTestSupport.token(KEYS.getPrivate(), header, claims);
  }

  private static String validToken() {
    return token(header(), claims());
  }

  private static VerificationResult verify(SnapshotReaderVerifier verifier, String token) {
    return verifier.verify("Bearer " + token);
  }

  @Test
  @DisplayName("accepts a valid JWT-typed token with SNAPSHOT_READER scope")
  void acceptsValidToken() {
    VerificationResult result = verify(verifier(), validToken());

    assertThat(result.status()).isEqualTo(Status.AUTHENTICATED);
    assertThat(result.readerId()).isEqualTo(READER);
    assertThat(result.jti()).isNotBlank();
  }

  @Test
  @DisplayName(
      "accepts service+jwt typ, roles arrays, and space-delimited scopes; rejects scalar role")
  void acceptsAlternativeTypAndScopeShapes() {
    Map<String, Object> serviceHeader = header();
    serviceHeader.put("typ", "service+jwt");
    Map<String, Object> rolesClaims = claims();
    rolesClaims.remove("scope");
    rolesClaims.put("roles", List.of("OTHER", "SNAPSHOT_READER"));
    assertThat(verify(verifier(), token(serviceHeader, rolesClaims)).status())
        .isEqualTo(Status.AUTHENTICATED);

    Map<String, Object> roleClaims = claims();
    roleClaims.put("scope", "OTHER SNAPSHOT_READER");
    assertThat(verify(verifier(), token(header(), roleClaims)).status())
        .isEqualTo(Status.AUTHENTICATED);

    Map<String, Object> singleRole = claims();
    singleRole.remove("scope");
    singleRole.put("role", "SNAPSHOT_READER");
    assertThat(verify(verifier(), token(header(), singleRole)).status())
        .isEqualTo(Status.FORBIDDEN);
  }

  @Test
  @DisplayName("rejects missing/invalid Authorization header shapes and oversized or unsafe tokens")
  void rejectsUnsafeAuthorizationShapes() {
    SnapshotReaderVerifier verifier = verifier();

    assertThat(verifier.verify(null).status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verifier.verify("").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verifier.verify("Basic abc").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verifier.verify("Bearer ").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verifier.verify("Bearer    ").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, validToken() + "\n").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, validToken() + " " + "x").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, "a.b").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, "a.b.c.d").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, "not-base64!.b.c").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, "a.b.c").status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(verify(verifier, "a".repeat(5000) + ".b.c").status()).isEqualTo(Status.UNAUTHORIZED);
    Map<String, Object> hugeClaims = claims();
    hugeClaims.put("pad", "x".repeat(4200));
    assertThat(verify(verifier, token(header(), hugeClaims)).status())
        .isEqualTo(Status.UNAUTHORIZED);
  }

  @Test
  @DisplayName("rejects malformed, duplicate-key, trailing-token, and non-object JSON")
  void rejectsStrictJsonViolations() {
    SnapshotReaderVerifier verifier = verifier();
    String claimsJson = MAPPER.writeValueAsString(claims());
    String headerJson = MAPPER.writeValueAsString(header());

    assertThat(
            verify(verifier, JwtTestSupport.signRaw(KEYS.getPrivate(), "{not-json", claimsJson))
                .status())
        .isEqualTo(Status.UNAUTHORIZED);
    assertThat(
            verify(
                    verifier,
                    JwtTestSupport.signRaw(
                        KEYS.getPrivate(),
                        "{\"alg\":\"RS256\",\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\""
                            + KID
                            + "\"}",
                        claimsJson))
                .status())
        .isEqualTo(Status.UNAUTHORIZED);
    assertThat(
            verify(
                    verifier,
                    JwtTestSupport.signRaw(
                        KEYS.getPrivate(),
                        headerJson,
                        "{\"iss\":\"" + READER + "\",\"iss\":\"" + READER + "\"}"))
                .status())
        .isEqualTo(Status.UNAUTHORIZED);
    assertThat(
            verify(
                    verifier,
                    JwtTestSupport.signRaw(KEYS.getPrivate(), headerJson, claimsJson + " trailing"))
                .status())
        .isEqualTo(Status.UNAUTHORIZED);
    assertThat(
            verify(verifier, JwtTestSupport.signRaw(KEYS.getPrivate(), headerJson, "[]")).status())
        .isEqualTo(Status.UNAUTHORIZED);
    assertThat(
            verify(verifier, JwtTestSupport.signRaw(KEYS.getPrivate(), "[]", claimsJson)).status())
        .isEqualTo(Status.UNAUTHORIZED);
  }

  @Test
  @DisplayName("rejects wrong alg, typ, kid, missing kid, crit, and unknown kid")
  void rejectsInvalidJwsHeader() {
    SnapshotReaderVerifier verifier = verifier();
    String claimsJson = MAPPER.writeValueAsString(claims());

    Map<String, Object> hs = header();
    hs.put("alg", "HS256");
    assertThat(verify(verifier, token(hs, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> noAlg = header();
    noAlg.remove("alg");
    assertThat(verify(verifier, token(noAlg, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> badTyp = header();
    badTyp.put("typ", "at+jwt");
    assertThat(verify(verifier, token(badTyp, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> noTyp = header();
    noTyp.remove("typ");
    assertThat(verify(verifier, token(noTyp, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> blankKid = header();
    blankKid.put("kid", " ");
    assertThat(verify(verifier, token(blankKid, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> noKid = header();
    noKid.remove("kid");
    assertThat(verify(verifier, token(noKid, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> crit = header();
    crit.put("crit", List.of("exp"));
    assertThat(verify(verifier, token(crit, claims())).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> unknownKid = header();
    unknownKid.put("kid", "unknown-kid");
    assertThat(verify(verifier, token(unknownKid, claims())).status())
        .isEqualTo(Status.UNAUTHORIZED);

    String otherKeyToken = JwtTestSupport.token(OTHER_KEYS.getPrivate(), header(), claims());
    assertThat(verify(verifier, otherKeyToken).status()).isEqualTo(Status.UNAUTHORIZED);
    assertThat(
            verify(verifier, JwtTestSupport.signRaw(KEYS.getPrivate(), "{not json", claimsJson))
                .status())
        .isEqualTo(Status.UNAUTHORIZED);
  }

  @Test
  @DisplayName("rejects unknown reader, disabled reader, and missing scope with correct status")
  void readerAllowlistAndScope() {
    SnapshotReaderVerifier verifier = verifier();
    Map<String, Object> unknownIssuer = claims();
    unknownIssuer.put("iss", "other-reader");
    unknownIssuer.put("sub", "other-reader");
    assertThat(verify(verifier, token(header(), unknownIssuer)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    // A disabled reader with no configured keys cannot prove possession, so it stays 401.
    assertThat(verify(verifier(false, "", 60), validToken()).status())
        .isEqualTo(Status.UNAUTHORIZED);

    SnapshotReaderVerifier disabled =
        verifier(false, JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()), 60);
    assertThat(verify(disabled, validToken()).status()).isEqualTo(Status.FORBIDDEN);
    // Without proof of the reader key, a disabled reader is indistinguishable from a bad token.
    String valid = validToken();
    String forged = valid.substring(0, valid.lastIndexOf('.') + 1) + "AAAA";
    assertThat(verify(disabled, forged).status()).isEqualTo(Status.UNAUTHORIZED);
    Map<String, Object> wrongAudience = claims();
    wrongAudience.put("aud", "casino-api");
    assertThat(verify(disabled, token(header(), wrongAudience)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> noScope = claims();
    noScope.remove("scope");
    assertThat(verify(verifier, token(header(), noScope)).status()).isEqualTo(Status.FORBIDDEN);

    Map<String, Object> wrongScope = claims();
    wrongScope.put("scope", "SOME_OTHER");
    assertThat(verify(verifier, token(header(), wrongScope)).status()).isEqualTo(Status.FORBIDDEN);

    SnapshotProperties disabledToggle =
        new SnapshotProperties(
            false,
            AUDIENCE,
            60,
            120,
            0,
            Map.of(
                READER,
                new SnapshotProperties.Reader(
                    true, JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()))));
    assertThat(verify(new SnapshotReaderVerifier(disabledToggle, clock), validToken()).status())
        .isEqualTo(Status.UNAUTHORIZED);
  }

  @Test
  @DisplayName("validates iss/sub/aud/iat/exp/nbf/ttl/jti claims with the injected Clock")
  void claimValidation() {
    SnapshotReaderVerifier verifier = verifier();

    Map<String, Object> subMismatch = claims();
    subMismatch.put("sub", "someone-else");
    assertThat(verify(verifier, token(header(), subMismatch)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> arrayAud = claims();
    arrayAud.put("aud", List.of(AUDIENCE));
    assertThat(verify(verifier, token(header(), arrayAud)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> wrongAud = claims();
    wrongAud.put("aud", "casino-api");
    assertThat(verify(verifier, token(header(), wrongAud)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> noAud = claims();
    noAud.remove("aud");
    assertThat(verify(verifier, token(header(), noAud)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> floatIat = claims();
    floatIat.put("iat", NOW_EPOCH + 0.5);
    assertThat(verify(verifier, token(header(), floatIat)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> missingIat = claims();
    missingIat.remove("iat");
    assertThat(verify(verifier, token(header(), missingIat)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> missingExp = claims();
    missingExp.remove("exp");
    assertThat(verify(verifier, token(header(), missingExp)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> expEqualsIat = claims();
    expEqualsIat.put("exp", NOW_EPOCH);
    assertThat(verify(verifier, token(header(), expEqualsIat)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> ttlTooLong = claims();
    ttlTooLong.put("exp", NOW_EPOCH + 61);
    assertThat(verify(verifier, token(header(), ttlTooLong)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> expAtNow = claims();
    expAtNow.put("iat", NOW_EPOCH - 60);
    expAtNow.put("exp", NOW_EPOCH);
    clock.setInstant(NOW);
    assertThat(verify(verifier, token(header(), expAtNow)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> expOneSecondAhead = claims();
    expOneSecondAhead.put("iat", NOW_EPOCH - 59);
    expOneSecondAhead.put("exp", NOW_EPOCH + 1);
    assertThat(verify(verifier, token(header(), expOneSecondAhead)).status())
        .isEqualTo(Status.AUTHENTICATED);

    Map<String, Object> nbfFuture = claims();
    nbfFuture.put("nbf", NOW_EPOCH + 1);
    assertThat(verify(verifier, token(header(), nbfFuture)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> nbfPast = claims();
    nbfPast.put("nbf", NOW_EPOCH - 1);
    assertThat(verify(verifier, token(header(), nbfPast)).status()).isEqualTo(Status.AUTHENTICATED);

    Map<String, Object> nbfFloat = claims();
    nbfFloat.put("nbf", NOW_EPOCH - 0.5);
    assertThat(verify(verifier, token(header(), nbfFloat)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> badJti = claims();
    badJti.put("jti", "1-1-1-1-1");
    assertThat(verify(verifier, token(header(), badJti)).status()).isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> missingJti = claims();
    missingJti.remove("jti");
    assertThat(verify(verifier, token(header(), missingJti)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> missingIss = claims();
    missingIss.remove("iss");
    assertThat(verify(verifier, token(header(), missingIss)).status())
        .isEqualTo(Status.UNAUTHORIZED);
  }

  @Test
  @DisplayName("rejects future iat and applies bounded skew consistently to iat/exp/nbf")
  void futureIatAndBoundedSkewBoundaries() {
    Map<String, Object> futureIat = claims();
    futureIat.put("iat", NOW_EPOCH + 1);
    futureIat.put("exp", NOW_EPOCH + 61);
    assertThat(verify(verifier(), token(header(), futureIat)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    SnapshotReaderVerifier skewed = verifierWithSkew(5);
    Map<String, Object> iatAtBoundary = claims();
    iatAtBoundary.put("iat", NOW_EPOCH + 5);
    iatAtBoundary.put("exp", NOW_EPOCH + 65);
    assertThat(verify(skewed, token(header(), iatAtBoundary)).status())
        .isEqualTo(Status.AUTHENTICATED);

    Map<String, Object> iatBeyondBoundary = claims();
    iatBeyondBoundary.put("iat", NOW_EPOCH + 6);
    iatBeyondBoundary.put("exp", NOW_EPOCH + 66);
    assertThat(verify(skewed, token(header(), iatBeyondBoundary)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    Map<String, Object> expWithinSkew = claims();
    expWithinSkew.put("iat", NOW_EPOCH - 60);
    expWithinSkew.put("exp", NOW_EPOCH);
    assertThat(verify(skewed, token(header(), expWithinSkew)).status())
        .isEqualTo(Status.AUTHENTICATED);
    clock.setInstant(NOW.plusSeconds(5));
    assertThat(verify(skewed, token(header(), expWithinSkew)).status())
        .isEqualTo(Status.UNAUTHORIZED);

    clock.setInstant(NOW);
    Map<String, Object> nbfAtBoundary = claims();
    nbfAtBoundary.put("nbf", NOW_EPOCH + 5);
    assertThat(verify(skewed, token(header(), nbfAtBoundary)).status())
        .isEqualTo(Status.AUTHENTICATED);
    Map<String, Object> nbfBeyondBoundary = claims();
    nbfBeyondBoundary.put("nbf", NOW_EPOCH + 6);
    assertThat(verify(skewed, token(header(), nbfBeyondBoundary)).status())
        .isEqualTo(Status.UNAUTHORIZED);
  }
}
