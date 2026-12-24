package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.wallet.config.WalletProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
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

/**
 * Hardened per-service RS256 Service JWT authentication filter for the isolated Chain 1 (ADR-006
 * D1). Never annotated with @Component; instantiated directly in {@code SecurityConfig}. All token
 * parsing/verification errors fail closed with leak-free RFC 7807 401/503 responses and {@code
 * Cache-Control: no-store}.
 */
public class InternalServiceJwtAuthenticationFilter extends OncePerRequestFilter {

  private static final Logger LOG =
      LoggerFactory.getLogger(InternalServiceJwtAuthenticationFilter.class);

  private static final String BEARER_PREFIX = "Bearer ";
  private static final int MAX_TOKEN_BYTES = 4096;
  private static final String ALGORITHM = "SHA256withRSA";
  private static final String EXPECTED_TYP_JWT = "JWT";
  private static final String EXPECTED_TYP_SERVICE_JWT = "service+jwt";
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

  private static final ObjectMapper STRICT_MAPPER = createStrictMapper();

  private static final String UNAUTHORIZED_DETAIL =
      "Missing, invalid, or expired internal service authentication credentials.";
  private static final String SERVICE_UNAVAILABLE_DETAIL =
      "Service temporarily unavailable. Please retry shortly.";

  private final InternalSecurityProperties properties;
  private final Clock clock;
  private final Map<String, RuntimeClientConfig> clients;

  public InternalServiceJwtAuthenticationFilter(
      InternalSecurityProperties properties, WalletProperties walletProperties, Clock clock) {
    this.properties = properties;
    this.clock = clock;
    this.clients = buildRuntimeClients(properties, walletProperties);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
      writeUnauthorized(response);
      return;
    }

    String token = authHeader.substring(BEARER_PREFIX.length());
    if (token.getBytes(StandardCharsets.UTF_8).length > MAX_TOKEN_BYTES
        || containsWhitespaceOrControlChars(token)) {
      writeUnauthorized(response);
      return;
    }

    Optional<AuthenticatedService> verified;
    try {
      verified = verifyServiceToken(token);
    } catch (ServiceUnavailableException ex) {
      writeServiceUnavailable(response);
      return;
    } catch (RuntimeException ex) {
      LOG.warn("Service token verification failed: {}", ex.getClass().getName());
      writeServiceUnavailable(response);
      return;
    }

    if (verified.isEmpty()) {
      writeUnauthorized(response);
      return;
    }

    AuthenticatedService service = verified.get();
    var authentication =
        new UsernamePasswordAuthenticationToken(
            service, null, Set.of(new SimpleGrantedAuthority("ROLE_GAME_SERVICE")));
    SecurityContextHolder.getContext().setAuthentication(authentication);
    filterChain.doFilter(request, response);
  }

  private static boolean containsWhitespaceOrControlChars(String token) {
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

    Map<String, Object> header;
    Map<String, Object> claims;
    byte[] signatureBytes;
    try {
      header = STRICT_MAPPER.readValue(URL_DECODER.decode(parts[0]), MAP_TYPE);
      claims = STRICT_MAPPER.readValue(URL_DECODER.decode(parts[1]), MAP_TYPE);
      signatureBytes = URL_DECODER.decode(parts[2]);
    } catch (Exception ex) {
      return Optional.empty();
    }

    if (!"RS256".equals(header.get("alg"))) {
      return Optional.empty();
    }
    Object typObj = header.get("typ");
    if (!(typObj instanceof String typ)
        || !(EXPECTED_TYP_JWT.equals(typ) || EXPECTED_TYP_SERVICE_JWT.equals(typ))) {
      return Optional.empty();
    }
    Object kidObj = header.get("kid");
    if (!(kidObj instanceof String kid) || kid.isBlank()) {
      return Optional.empty();
    }
    if (header.containsKey("crit")) {
      return Optional.empty();
    }

    Object issObj = claims.get("iss");
    if (!(issObj instanceof String iss) || iss.isBlank()) {
      return Optional.empty();
    }
    RuntimeClientConfig client = clients.get(iss);
    if (client == null) {
      return Optional.empty();
    }
    if (client.status() != InternalSecurityProperties.ClientStatus.ACTIVE) {
      throw new ServiceUnavailableException();
    }
    RSAPublicKey publicKey = client.keys().get(kid);
    if (publicKey == null) {
      return Optional.empty();
    }

    String signingInput = parts[0] + "." + parts[1];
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

    Instant now = clock.instant();
    long nowEpoch = now.getEpochSecond();

    Object audObj = claims.get("aud");
    if (!(audObj instanceof String aud) || !properties.audience().equals(aud)) {
      return Optional.empty();
    }
    Object subObj = claims.get("sub");
    if (!(subObj instanceof String sub) || !sub.equals(iss)) {
      return Optional.empty();
    }

    Long iat = integerClaim(claims, "iat");
    Long exp = integerClaim(claims, "exp");
    if (iat == null || exp == null) {
      return Optional.empty();
    }
    if (iat > nowEpoch + properties.clockSkewSeconds()) {
      return Optional.empty();
    }
    if (exp <= iat) {
      return Optional.empty();
    }
    if (exp <= nowEpoch - properties.clockSkewSeconds()) {
      return Optional.empty();
    }
    if (exp - iat > properties.maxTokenTtlSeconds()) {
      return Optional.empty();
    }

    if (claims.containsKey("nbf")) {
      Long nbf = integerClaim(claims, "nbf");
      if (nbf == null || nbf > nowEpoch + properties.clockSkewSeconds()) {
        return Optional.empty();
      }
    }

    Object jtiObj = claims.get("jti");
    if (!(jtiObj instanceof String jti) || jti.isBlank()) {
      return Optional.empty();
    }
    try {
      UUID.fromString(jti);
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }

    return Optional.of(
        new AuthenticatedService(
            iss,
            jti,
            client.allowedGameIds(),
            client.maxWagerAmount(),
            client.maxPayoutAmount(),
            client.allowedOperations()));
  }

  private static @Nullable Long integerClaim(Map<String, Object> claims, String name) {
    Object value = claims.get(name);
    if (value instanceof Integer intValue) {
      return intValue.longValue();
    }
    if (value instanceof Long longValue) {
      return longValue;
    }
    return null;
  }

  private static ObjectMapper createStrictMapper() {
    StreamReadConstraints constraints =
        StreamReadConstraints.builder().maxNestingDepth(10).maxStringLength(2048).build();
    JsonFactory factory = JsonFactory.builder().streamReadConstraints(constraints).build();
    ObjectMapper mapper = new ObjectMapper(factory);
    mapper.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    return mapper;
  }

  private static Map<String, RuntimeClientConfig> buildRuntimeClients(
      InternalSecurityProperties properties, WalletProperties walletProperties) {
    Map<String, RuntimeClientConfig> runtime = new HashMap<>();
    Map<String, InternalSecurityProperties.ClientConfig> configured = properties.clients();
    if (configured == null) {
      return Map.of();
    }
    for (Map.Entry<String, InternalSecurityProperties.ClientConfig> entry : configured.entrySet()) {
      InternalSecurityProperties.ClientConfig client = entry.getValue();
      InternalSecurityProperties.ClientStatus status =
          InternalSecurityProperties.clientStatus(client);
      if (status != InternalSecurityProperties.ClientStatus.ACTIVE) {
        runtime.put(
            entry.getKey(),
            new RuntimeClientConfig(
                status, Map.of(), Set.of(), BigDecimal.ZERO, BigDecimal.ZERO, null));
        continue;
      }
      Map<String, RSAPublicKey> parsedKeys = new HashMap<>();
      for (Map.Entry<String, String> keyEntry : client.keys().entrySet()) {
        if (keyEntry.getValue() == null || keyEntry.getValue().isBlank()) {
          continue;
        }
        parsedKeys.put(
            keyEntry.getKey(),
            RsaPemParser.parseServicePublicKey(keyEntry.getKey(), keyEntry.getValue()));
      }
      BigDecimal maxWager =
          client.configuredMaxWagerAmount() != null
              ? client.configuredMaxWagerAmount()
              : walletProperties.maxWagerAmount();
      BigDecimal maxPayout =
          client.configuredMaxPayoutAmount() != null
              ? client.configuredMaxPayoutAmount()
              : walletProperties.maxPayoutAmount();
      runtime.put(
          entry.getKey(),
          new RuntimeClientConfig(
              status,
              Map.copyOf(parsedKeys),
              client.allowedGameIds(),
              java.util.Objects.requireNonNull(maxWager),
              java.util.Objects.requireNonNull(maxPayout),
              client.allowedOperations() == null ? null : Set.copyOf(client.allowedOperations())));
    }
    return Map.copyOf(runtime);
  }

  private void writeUnauthorized(HttpServletResponse response) throws IOException {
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
                + UNAUTHORIZED_DETAIL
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
                + "\"detail\":\""
                + SERVICE_UNAVAILABLE_DETAIL
                + "\","
                + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}");
  }

  private record RuntimeClientConfig(
      InternalSecurityProperties.ClientStatus status,
      Map<String, RSAPublicKey> keys,
      Set<String> allowedGameIds,
      BigDecimal maxWagerAmount,
      BigDecimal maxPayoutAmount,
      @Nullable Set<String> allowedOperations) {}

  private static final class ServiceUnavailableException extends RuntimeException {}
}
