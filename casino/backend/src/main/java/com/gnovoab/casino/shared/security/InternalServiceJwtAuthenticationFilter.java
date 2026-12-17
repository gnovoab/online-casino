package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class InternalServiceJwtAuthenticationFilter extends OncePerRequestFilter {

  private static final String BEARER_PREFIX = "Bearer ";
  private static final int MAX_TOKEN_BYTES = 4096;
  private static final String ALGORITHM = "SHA256withRSA";
  private static final String EXPECTED_TYP_JWT = "JWT";
  private static final String EXPECTED_TYP_SERVICE_JWT = "service+jwt";
  private static final String CLAIM_ISS = "iss";
  private static final String CLAIM_SUB = "sub";
  private static final String CLAIM_AUD = "aud";
  private static final String CLAIM_IAT = "iat";
  private static final String CLAIM_EXP = "exp";
  private static final String CLAIM_NBF = "nbf";
  private static final String CLAIM_JTI = "jti";
  private static final String CLAIM_CRIT = "crit";
  private static final String HEADER_ALG = "alg";
  private static final String HEADER_TYP = "typ";
  private static final String HEADER_KID = "kid";

  private static final Logger LOG =
      LoggerFactory.getLogger(InternalServiceJwtAuthenticationFilter.class);

  private static final ObjectMapper STRICT_MAPPER =
      JsonMapper.builder()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .configure(JsonParser.Feature.ALLOW_UNQUOTED_FIELD_NAMES, false)
          .configure(JsonParser.Feature.ALLOW_SINGLE_QUOTES, false)
          .configure(JsonParser.Feature.ALLOW_YAML_COMMENTS, false)
          .build();

  private final InternalSecurityProperties properties;
  private final Clock clock;

  public InternalServiceJwtAuthenticationFilter(
      InternalSecurityProperties properties, Clock clock) {
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
      writeUnauthorized(response, "Missing or invalid Authorization header");
      return;
    }

    String token = authHeader.substring(BEARER_PREFIX.length());
    // Pre-parse guardrails: reject oversized tokens and tokens with whitespace/control chars
    if (token.getBytes(StandardCharsets.US_ASCII).length > MAX_TOKEN_BYTES) {
      writeUnauthorized(response, "Token exceeds maximum size");
      return;
    }
    if (containsWhitespaceOrControlChars(token)) {
      writeUnauthorized(response, "Token contains invalid characters");
      return;
    }

    Optional<AuthenticatedService> verified;
    try {
      verified = verifyServiceToken(token);
    } catch (RuntimeException ex) {
      LOG.warn("Service token verification failed: {}", ex.getClass().getName());
      writeServiceUnavailable(response);
      return;
    }

    if (verified.isEmpty()) {
      writeUnauthorized(response, "Invalid or expired service token");
      return;
    }

    AuthenticatedService service = verified.get();
    var authentication =
        new UsernamePasswordAuthenticationToken(
            service, null, Set.of(new SimpleGrantedAuthority("ROLE_GAME_SERVICE")));
    SecurityContextHolder.getContext().setAuthentication(authentication);
    filterChain.doFilter(request, response);
  }

  private boolean containsWhitespaceOrControlChars(String token) {
    for (int i = 0; i < token.length(); i++) {
      char c = token.charAt(i);
      if (c < 0x21 || c >= 0x7F) {
        return true;
      }
    }
    return false;
  }

  private Optional<AuthenticatedService> verifyServiceToken(String token) {
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      return Optional.empty();
    }

    // Parse header with strict JSON
    Map<String, Object> header;
    try {
      header = STRICT_MAPPER.readValue(Base64.getUrlDecoder().decode(parts[0]), Map.class);
    } catch (Exception ex) {
      return Optional.empty();
    }

    // Algorithm hardening: require alg == RS256
    if (!"RS256".equals(header.get(HEADER_ALG))) {
      return Optional.empty();
    }

    // Header typ must be JWT or service+jwt
    Object typObj = header.get(HEADER_TYP);
    if (!(typObj instanceof String typ)
        || !(EXPECTED_TYP_JWT.equals(typ) || EXPECTED_TYP_SERVICE_JWT.equals(typ))) {
      return Optional.empty();
    }

    // Require non-blank kid
    Object kidObj = header.get(HEADER_KID);
    if (!(kidObj instanceof String kid) || kid.isBlank()) {
      return Optional.empty();
    }

    // Reject tokens with crit header
    if (header.containsKey(CLAIM_CRIT)) {
      return Optional.empty();
    }

    // Parse payload with strict JSON
    Map<String, Object> claims;
    try {
      claims = STRICT_MAPPER.readValue(Base64.getUrlDecoder().decode(parts[1]), Map.class);
    } catch (Exception ex) {
      return Optional.empty();
    }

    // Verify signature with RSAPublicKey only (no dynamic algorithm dispatch)
    String signingInput = parts[0] + "." + parts[1];
    byte[] signatureBytes;
    try {
      signatureBytes = Base64.getUrlDecoder().decode(parts[2]);
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }

    // Get client config by iss
    Object issObj = claims.get(CLAIM_ISS);
    if (!(issObj instanceof String iss) || iss.isBlank()) {
      return Optional.empty();
    }

    ClientConfig clientConfig = getClientConfig(iss);
    if (clientConfig == null) {
      return Optional.empty();
    }

    // Select key by kid
    String publicKeyPem = clientConfig.keys().get(kid);
    if (publicKeyPem == null || publicKeyPem.isBlank()) {
      return Optional.empty();
    }

    PublicKey publicKey = parseRsaPublicKey(publicKeyPem);
    if (publicKey == null) {
      return Optional.empty();
    }

    try {
      Signature verifier = Signature.getInstance(ALGORITHM);
      verifier.initVerify(publicKey);
      verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
      if (!verifier.verify(signatureBytes)) {
        return Optional.empty();
      }
    } catch (GeneralSecurityException ex) {
      return Optional.empty();
    }

    // Full claim validation using injected Clock
    Instant now = clock.instant();
    long nowEpoch = now.getEpochSecond();

    // aud: exact single string equal to configured audience
    Object audObj = claims.get(CLAIM_AUD);
    if (!(audObj instanceof String aud) || !properties.audience().equals(aud)) {
      return Optional.empty();
    }

    // sub must equal iss
    Object subObj = claims.get(CLAIM_SUB);
    if (!(subObj instanceof String sub) || !sub.equals(iss)) {
      return Optional.empty();
    }

    // iat: integer, iat <= now + clockSkewSeconds
    Object iatObj = claims.get(CLAIM_IAT);
    if (!(iatObj instanceof Number iatNum)) {
      return Optional.empty();
    }
    long iat = iatNum.longValue();
    if (iat > nowEpoch + properties.clockSkewSeconds()) {
      return Optional.empty();
    }

    // exp: integer, exp > now - clockSkewSeconds, exp > iat, exp - iat <= maxTokenTtlSeconds
    Object expObj = claims.get(CLAIM_EXP);
    if (!(expObj instanceof Number expNum)) {
      return Optional.empty();
    }
    long exp = expNum.longValue();
    if (exp <= iat) {
      return Optional.empty();
    }
    if (exp <= nowEpoch - properties.clockSkewSeconds()) {
      return Optional.empty();
    }
    if (exp - iat > properties.maxTokenTtlSeconds()) {
      return Optional.empty();
    }

    // nbf: optional integer, nbf <= now + clockSkewSeconds
    Object nbfObj = claims.get(CLAIM_NBF);
    if (nbfObj != null) {
      if (!(nbfObj instanceof Number nbfNum)) {
        return Optional.empty();
      }
      long nbf = nbfNum.longValue();
      if (nbf > nowEpoch + properties.clockSkewSeconds()) {
        return Optional.empty();
      }
    }

    // jti: valid UUID string
    Object jtiObj = claims.get(CLAIM_JTI);
    if (!(jtiObj instanceof String jti) || jti.isBlank()) {
      return Optional.empty();
    }
    try {
      UUID.fromString(jti);
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }

    // Build AuthenticatedService principal
    return Optional.of(
        new AuthenticatedService(
            iss,
            jti,
            clientConfig.allowedGameIds(),
            clientConfig.maxWagerAmount(),
            clientConfig.maxPayoutAmount()));
  }

  private @Nullable ClientConfig getClientConfig(String iss) {
    if (properties.clients() == null) {
      return null;
    }
    InternalSecurityProperties.ClientConfig src = properties.clients().get(iss);
    if (src == null) {
      return null;
    }
    return new ClientConfig(
        src.keys(), src.allowedGameIds(), src.maxWagerAmount(), src.maxPayoutAmount());
  }

  private @Nullable PublicKey parseRsaPublicKey(String pem) {
    try {
      String stripped =
          pem.replaceAll("-----BEGIN [A-Z ]+-----", "")
              .replaceAll("-----END [A-Z ]+-----", "")
              .replaceAll("\\s+", "");
      byte[] keyBytes = Base64.getDecoder().decode(stripped);
      KeyFactory kf = KeyFactory.getInstance("RSA");
      PublicKey publicKey = kf.generatePublic(new X509EncodedKeySpec(keyBytes));
      // Ensure it's an RSAPublicKey with sufficient key size
      if (publicKey instanceof java.security.interfaces.RSAPublicKey rsaPub) {
        if (rsaPub.getModulus().bitLength() < 2048) {
          return null;
        }
        if (rsaPub.getPublicExponent().compareTo(java.math.BigInteger.valueOf(65537)) < 0) {
          return null;
        }
      }
      return publicKey;
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      return null;
    }
  }

  private void writeUnauthorized(HttpServletResponse response, String detail) throws IOException {
    response.setStatus(HttpStatus.UNAUTHORIZED.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response
        .getWriter()
        .write(
            "{\"type\":\"https://casino.gnovoab.com/errors/unauthorized\","
                + "\"title\":\"Unauthorized\","
                + "\"status\":401,"
                + "\"detail\":\""
                + detail
                + "\","
                + "\"errorCode\":\"UNAUTHORIZED\"}");
  }

  private void writeServiceUnavailable(HttpServletResponse response) throws IOException {
    response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response
        .getWriter()
        .write(
            "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
                + "\"title\":\"Service Unavailable\","
                + "\"status\":503,"
                + "\"detail\":\"Service temporarily unavailable. Please retry shortly.\","
                + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}");
  }

  private record ClientConfig(
      Map<String, String> keys,
      Set<String> allowedGameIds,
      BigDecimal maxWagerAmount,
      BigDecimal maxPayoutAmount) {}
}
