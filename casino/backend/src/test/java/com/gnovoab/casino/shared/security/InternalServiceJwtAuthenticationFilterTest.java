package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.gnovoab.casino.wallet.config.WalletProperties;
import jakarta.servlet.FilterChain;
import java.math.BigDecimal;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("InternalServiceJwtAuthenticationFilter Tests (TM-H1, D1)")
class InternalServiceJwtAuthenticationFilterTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
  private static final long NOW_EPOCH = NOW.getEpochSecond();
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final KeyPair KEY_1 = ServiceJwtTestSupport.generateKeyPair();
  private static final KeyPair KEY_2 = ServiceJwtTestSupport.generateKeyPair();
  private static final KeyPair UNKNOWN_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final WalletProperties WALLET_PROPERTIES =
      new WalletProperties(
          new BigDecimal("10000.00"), new BigDecimal("1000000.00"), 48, new BigDecimal("1000"));

  private InternalServiceJwtAuthenticationFilter filter;

  @BeforeEach
  void setUp() {
    InternalSecurityProperties properties =
        new InternalSecurityProperties(
            true,
            "casino-wallet-internal",
            300,
            30,
            true,
            600,
            600,
            600,
            600,
            8192,
            0.60,
            Map.of(
                "slot-engine",
                new InternalSecurityProperties.ClientConfig(
                    true,
                    Map.of(
                        "kid-1", ServiceJwtTestSupport.publicPem(KEY_1),
                        "kid-2", ServiceJwtTestSupport.publicPem(KEY_2)),
                    Set.of("classic-3reel"),
                    new BigDecimal("1000.00"),
                    new BigDecimal("250000.00"),
                    null,
                    null,
                    null,
                    null,
                    null)));
    filter = new InternalServiceJwtAuthenticationFilter(properties, WALLET_PROPERTIES, CLOCK);
    SecurityContextHolder.clearContext();
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Valid RS256 token authenticates ROLE_GAME_SERVICE with exact allowedGameIds/caps")
  void validTokenAuthenticates() throws Exception {
    String token =
        ServiceJwtTestSupport.signServiceToken(KEY_1, "kid-1", "slot-engine", NOW_EPOCH, null);
    MockHttpServletRequest request = requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    var authentication =
        Objects.requireNonNull(SecurityContextHolder.getContext().getAuthentication());
    assertThat(authentication.getAuthorities())
        .extracting(Object::toString)
        .containsExactly("ROLE_GAME_SERVICE");
    AuthenticatedService principal =
        Objects.requireNonNull((AuthenticatedService) authentication.getPrincipal());
    assertThat(principal.serviceId()).isEqualTo("slot-engine");
    assertThat(principal.allowedGameIds()).containsExactly("classic-3reel");
    assertThat(principal.isGameAllowed("classic-3reel")).isTrue();
    assertThat(principal.isGameAllowed("classic-3reel-vip")).isFalse();
    assertThat(principal.maxWagerAmount()).isEqualByComparingTo("1000.00");
    assertThat(principal.maxPayoutAmount()).isEqualByComparingTo("250000.00");
    assertThat(principal.allowedOperations()).isNull();
  }

  @Test
  @DisplayName("Explicit allowedOperations is carried to the authenticated principal")
  void allowedOperationsCarried() throws Exception {
    InternalSecurityProperties properties =
        new InternalSecurityProperties(
            true,
            "casino-wallet-internal",
            300,
            30,
            true,
            600,
            600,
            600,
            600,
            8192,
            0.60,
            Map.of(
                "slot-engine",
                new InternalSecurityProperties.ClientConfig(
                    true,
                    Map.of("kid-1", ServiceJwtTestSupport.publicPem(KEY_1)),
                    Set.of("classic-3reel"),
                    new BigDecimal("1000.00"),
                    new BigDecimal("250000.00"),
                    Set.of("wagers", "payouts", "ledger-entries"),
                    null,
                    null,
                    null,
                    null)));
    InternalServiceJwtAuthenticationFilter opsFilter =
        new InternalServiceJwtAuthenticationFilter(properties, WALLET_PROPERTIES, CLOCK);
    String token =
        ServiceJwtTestSupport.signServiceToken(KEY_1, "kid-1", "slot-engine", NOW_EPOCH, null);
    MockHttpServletRequest request = requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    opsFilter.doFilter(request, response, chain);
    verify(chain).doFilter(request, response);
    AuthenticatedService principal =
        Objects.requireNonNull(
            (AuthenticatedService)
                Objects.requireNonNull(SecurityContextHolder.getContext().getAuthentication())
                    .getPrincipal());
    assertThat(principal.allowedOperations())
        .containsExactlyInAnyOrder("wagers", "payouts", "ledger-entries");
  }

  @Test
  @DisplayName("Known disabled client issuer returns 503 SERVICE_UNAVAILABLE without key parsing")
  void disabledClientReturns503() throws Exception {
    InternalSecurityProperties properties =
        new InternalSecurityProperties(
            true,
            "casino-wallet-internal",
            300,
            30,
            true,
            600,
            600,
            600,
            600,
            8192,
            0.60,
            Map.of(
                "slot-engine",
                new InternalSecurityProperties.ClientConfig(
                    true,
                    Map.of("kid-1", ServiceJwtTestSupport.publicPem(KEY_1)),
                    Set.of("classic-3reel"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null),
                "virtual-football",
                new InternalSecurityProperties.ClientConfig(
                    false,
                    Map.of(),
                    Set.of("virtual-football"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null)));
    InternalServiceJwtAuthenticationFilter statusFilter =
        new InternalServiceJwtAuthenticationFilter(properties, WALLET_PROPERTIES, CLOCK);
    String disabledToken =
        ServiceJwtTestSupport.signServiceToken(
            UNKNOWN_KEY, "virtual-football-2026-01", "virtual-football", NOW_EPOCH, null);
    assertUnavailable(statusFilter, disabledToken);

    // Structural/header invalidity still returns 401 before issuer status classification.
    Map<String, Object> badAlg = new LinkedHashMap<>();
    badAlg.put("alg", "none");
    badAlg.put("typ", "JWT");
    badAlg.put("kid", "virtual-football-2026-01");
    Map<String, Object> claims = ServiceJwtTestSupport.validClaims("virtual-football", NOW_EPOCH);
    String badAlgToken = ServiceJwtTestSupport.signJson(badAlg, claims, UNKNOWN_KEY.getPrivate());
    assertUnauthorizedWith(statusFilter, badAlgToken);
  }

  @Test
  @DisplayName("Enabled client with missing key is UNAVAILABLE (503) while another client works")
  void missingKeyEnabledClientReturns503WhileOtherWorks() throws Exception {
    InternalSecurityProperties properties =
        new InternalSecurityProperties(
            true,
            "casino-wallet-internal",
            300,
            30,
            true,
            600,
            600,
            600,
            600,
            8192,
            0.60,
            Map.of(
                "slot-engine",
                new InternalSecurityProperties.ClientConfig(
                    true,
                    Map.of("kid-1", ServiceJwtTestSupport.publicPem(KEY_1)),
                    Set.of("classic-3reel"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null),
                "virtual-football",
                new InternalSecurityProperties.ClientConfig(
                    true,
                    Map.of(),
                    Set.of("virtual-football"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null)));
    InternalServiceJwtAuthenticationFilter statusFilter =
        new InternalServiceJwtAuthenticationFilter(properties, WALLET_PROPERTIES, CLOCK);
    String unavailableToken =
        ServiceJwtTestSupport.signServiceToken(
            UNKNOWN_KEY, "virtual-football-2026-01", "virtual-football", NOW_EPOCH, null);
    assertUnavailable(statusFilter, unavailableToken);

    SecurityContextHolder.clearContext();
    String slotToken =
        ServiceJwtTestSupport.signServiceToken(KEY_1, "kid-1", "slot-engine", NOW_EPOCH, null);
    MockHttpServletRequest slotReq = requestWithToken(slotToken);
    MockHttpServletResponse slotRes = new MockHttpServletResponse();
    FilterChain slotChain = mock(FilterChain.class);
    statusFilter.doFilter(slotReq, slotRes, slotChain);
    verify(slotChain).doFilter(slotReq, slotRes);
  }

  private void assertUnavailable(InternalServiceJwtAuthenticationFilter target, String token)
      throws Exception {
    SecurityContextHolder.clearContext();
    MockHttpServletRequest request = requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    target.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString())
        .contains("\"status\":503")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"");
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  private void assertUnauthorizedWith(InternalServiceJwtAuthenticationFilter target, String token)
      throws Exception {
    SecurityContextHolder.clearContext();
    MockHttpServletRequest request = requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    target.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(response.getContentAsString()).contains("UNAUTHORIZED");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Multi-key rotation accepts both active kids and rejects an unknown key kid")
  void multiKeyRotationAndRevocation() throws Exception {
    String tokenKid2 =
        ServiceJwtTestSupport.signServiceToken(KEY_2, "kid-2", "slot-engine", NOW_EPOCH, null);
    MockHttpServletRequest request = requestWithToken(tokenKid2);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    verify(chain).doFilter(request, response);
    SecurityContextHolder.clearContext();

    String revokedToken =
        ServiceJwtTestSupport.signServiceToken(
            KEY_2, "kid-removed", "slot-engine", NOW_EPOCH, null);
    assertUnauthorized(revokedToken);
  }

  @Test
  @DisplayName("typ service+jwt is accepted alongside JWT")
  void serviceJwtTypAccepted() throws Exception {
    Map<String, Object> headerOverrides = new LinkedHashMap<>();
    headerOverrides.put("typ", "service+jwt");
    String token =
        ServiceJwtTestSupport.signServiceToken(
            KEY_1, "kid-1", "slot-engine", NOW_EPOCH, headerOverrides);
    MockHttpServletRequest request = requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    verify(chain).doFilter(request, response);
  }

  @Test
  @DisplayName("Oversized, whitespace, control-character, missing, and malformed headers fail 401")
  void preParseGuards() throws Exception {
    assertUnauthorized(null);
    assertUnauthorized("not-a-jwt");
    assertUnauthorized("a".repeat(4097));
    assertUnauthorized("abc def.ghi.jkl");
    assertUnauthorized("abc\tdef.ghi.jkl");

    MockHttpServletRequest nonBearer = new MockHttpServletRequest("POST", "/v1/internal/test");
    nonBearer.addHeader(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(nonBearer, response, chain);
    assertThat(response.getStatus()).isEqualTo(401);
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Algorithm/type/kid/crit header hardening rejects every invalid header variant")
  void headerHardening() throws Exception {
    for (Map.Entry<String, Object> override :
        Map.<String, Object>of(
                "alg", "none",
                "typ", "at+jwt",
                "crit", java.util.List.of("exp"))
            .entrySet()) {
      Map<String, Object> overrides = new LinkedHashMap<>();
      overrides.put(override.getKey(), override.getValue());
      String token =
          ServiceJwtTestSupport.signServiceToken(
              KEY_1, "kid-1", "slot-engine", NOW_EPOCH, overrides);
      assertUnauthorized(token);
    }

    Map<String, Object> hsHeader = new LinkedHashMap<>();
    hsHeader.put("alg", "HS256");
    hsHeader.put("typ", "JWT");
    hsHeader.put("kid", "kid-1");
    Map<String, Object> claims = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    String hsToken = ServiceJwtTestSupport.signJson(hsHeader, claims, KEY_1.getPrivate());
    assertUnauthorized(hsToken);

    Map<String, Object> missingKidHeader = new LinkedHashMap<>();
    missingKidHeader.put("alg", "RS256");
    missingKidHeader.put("typ", "JWT");
    String missingKid =
        ServiceJwtTestSupport.signJson(missingKidHeader, claims, KEY_1.getPrivate());
    assertUnauthorized(missingKid);

    String unknownKid =
        ServiceJwtTestSupport.signServiceToken(
            UNKNOWN_KEY, "kid-unknown", "slot-engine", NOW_EPOCH, null);
    assertUnauthorized(unknownKid);
  }

  @Test
  @DisplayName("Strict JSON duplicate keys in header or payload are rejected")
  void duplicateJsonKeysRejected() throws Exception {
    Map<String, Object> claims = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    String headerJson = "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"kid-1\",\"kid\":\"kid-1\"}";
    String payloadJson = ServiceJwtTestSupport.toJson(claims);
    String duplicateHeader =
        ServiceJwtTestSupport.signRaw(headerJson, payloadJson, KEY_1.getPrivate());
    assertUnauthorized(duplicateHeader);

    String duplicateClaims =
        "{\"iss\":\"slot-engine\",\"sub\":\"slot-engine\",\"aud\":\"casino-wallet-internal\","
            + "\"iat\":"
            + (NOW_EPOCH - 10)
            + ",\"exp\":"
            + (NOW_EPOCH + 50)
            + ",\"jti\":\""
            + UUID.randomUUID()
            + "\",\"iss\":\"slot-engine\"}";
    String duplicatePayload =
        ServiceJwtTestSupport.signRaw(
            ServiceJwtTestSupport.toJson(ServiceJwtTestSupport.header("kid-1")),
            duplicateClaims,
            KEY_1.getPrivate());
    assertUnauthorized(duplicatePayload);
  }

  @Test
  @DisplayName("Claim validation rejects aud arrays/wrong aud, unknown iss, and sub != iss")
  void issuerAudienceSubjectValidated() throws Exception {
    Map<String, Object> audArray = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    audArray.put("aud", java.util.List.of("casino-wallet-internal"));
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), audArray, KEY_1.getPrivate()));

    Map<String, Object> wrongAud = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    wrongAud.put("aud", "casino-api");
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), wrongAud, KEY_1.getPrivate()));

    Map<String, Object> wrongSub = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    wrongSub.put("sub", "other-service");
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), wrongSub, KEY_1.getPrivate()));

    Map<String, Object> unknownIss =
        ServiceJwtTestSupport.validClaims("unknown-service", NOW_EPOCH);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), unknownIss, KEY_1.getPrivate()));
  }

  @Test
  @DisplayName("Numeric time claims must be integer JSON numbers within skew/TTL bounds")
  void timeClaimsValidated() throws Exception {
    Map<String, Object> floatIat = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    floatIat.put("iat", NOW_EPOCH - 10 + 0.5);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), floatIat, KEY_1.getPrivate()));

    Map<String, Object> stringExp = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    stringExp.put("exp", String.valueOf(NOW_EPOCH + 50));
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), stringExp, KEY_1.getPrivate()));

    Map<String, Object> stringNbf = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    stringNbf.put("nbf", String.valueOf(NOW_EPOCH));
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), stringNbf, KEY_1.getPrivate()));

    Map<String, Object> tooLongTtl = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    tooLongTtl.put("iat", NOW_EPOCH);
    tooLongTtl.put("exp", NOW_EPOCH + 301);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), tooLongTtl, KEY_1.getPrivate()));

    Map<String, Object> expNotAfterIat =
        ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    expNotAfterIat.put("iat", NOW_EPOCH);
    expNotAfterIat.put("exp", NOW_EPOCH);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), expNotAfterIat, KEY_1.getPrivate()));

    Map<String, Object> expiredBeyondSkew =
        ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    expiredBeyondSkew.put("iat", NOW_EPOCH - 100);
    expiredBeyondSkew.put("exp", NOW_EPOCH - 31);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), expiredBeyondSkew, KEY_1.getPrivate()));

    Map<String, Object> expiredWithinSkew =
        ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    expiredWithinSkew.put("iat", NOW_EPOCH - 90);
    expiredWithinSkew.put("exp", NOW_EPOCH - 20);
    MockHttpServletRequest skewReq =
        requestWithToken(
            ServiceJwtTestSupport.signJson(
                ServiceJwtTestSupport.header("kid-1"), expiredWithinSkew, KEY_1.getPrivate()));
    MockHttpServletResponse skewRes = new MockHttpServletResponse();
    FilterChain skewChain = mock(FilterChain.class);
    filter.doFilter(skewReq, skewRes, skewChain);
    verify(skewChain).doFilter(skewReq, skewRes);
    SecurityContextHolder.clearContext();

    Map<String, Object> futureNbf = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    futureNbf.put("nbf", NOW_EPOCH + 31);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), futureNbf, KEY_1.getPrivate()));

    Map<String, Object> futureIat = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    futureIat.put("iat", NOW_EPOCH + 31);
    futureIat.put("exp", NOW_EPOCH + 60);
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), futureIat, KEY_1.getPrivate()));
  }

  @Test
  @DisplayName("Non-UUID jti and invalid signature are rejected")
  void jtiAndSignatureValidated() throws Exception {
    Map<String, Object> badJti = ServiceJwtTestSupport.validClaims("slot-engine", NOW_EPOCH);
    badJti.put("jti", "not-a-uuid");
    assertUnauthorized(
        ServiceJwtTestSupport.signJson(
            ServiceJwtTestSupport.header("kid-1"), badJti, KEY_1.getPrivate()));

    String signedByWrongKey =
        ServiceJwtTestSupport.signServiceToken(
            UNKNOWN_KEY, "kid-1", "slot-engine", NOW_EPOCH, null);
    assertUnauthorized(signedByWrongKey);
  }

  @Test
  @DisplayName("Missing configured caps fall back to global wallet ceilings")
  void defaultCapsUseGlobalCeilings() throws Exception {
    InternalSecurityProperties properties =
        new InternalSecurityProperties(
            true,
            "casino-wallet-internal",
            300,
            30,
            true,
            600,
            600,
            600,
            600,
            8192,
            0.60,
            Map.of(
                "slot-engine",
                new InternalSecurityProperties.ClientConfig(
                    true,
                    Map.of("kid-1", ServiceJwtTestSupport.publicPem(KEY_1)),
                    Set.of("classic-3reel"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null)));
    InternalServiceJwtAuthenticationFilter defaultFilter =
        new InternalServiceJwtAuthenticationFilter(properties, WALLET_PROPERTIES, CLOCK);
    String token =
        ServiceJwtTestSupport.signServiceToken(KEY_1, "kid-1", "slot-engine", NOW_EPOCH, null);
    MockHttpServletRequest request = requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    defaultFilter.doFilter(request, response, chain);
    var authentication =
        Objects.requireNonNull(SecurityContextHolder.getContext().getAuthentication());
    AuthenticatedService principal =
        Objects.requireNonNull((AuthenticatedService) authentication.getPrincipal());
    assertThat(principal.maxWagerAmount()).isEqualByComparingTo("10000.00");
    assertThat(principal.maxPayoutAmount()).isEqualByComparingTo("1000000.00");
  }

  private void assertUnauthorized(@Nullable String token) throws Exception {
    SecurityContextHolder.clearContext();
    MockHttpServletRequest request =
        token == null
            ? new MockHttpServletRequest("POST", "/v1/internal/wallets/x/wagers")
            : requestWithToken(token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString())
        .contains("\"status\":401")
        .contains("\"errorCode\":\"UNAUTHORIZED\"");
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  private static MockHttpServletRequest requestWithToken(String token) {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/x/wagers");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    return request;
  }
}
