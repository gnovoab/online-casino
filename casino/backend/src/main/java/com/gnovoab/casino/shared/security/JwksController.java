package com.gnovoab.casino.shared.security;

import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public key discovery endpoint ({@code GET /.well-known/jwks.json}, ADR-006 D2). Returns the
 * startup-precomputed immutable JWKS DTO with ETag and public cache headers. Conditional requests
 * with a matching {@code If-None-Match} receive {@code 304 Not Modified}.
 */
@RestController
public class JwksController {

  static final String JWKS_CACHE_CONTROL = "public, max-age=300, stale-while-revalidate=60";

  private final JwtService jwtService;

  public JwksController(JwtService jwtService) {
    this.jwtService = jwtService;
  }

  @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<JwksResponse> getJwks(
      @RequestHeader(name = HttpHeaders.IF_NONE_MATCH, required = false)
          @Nullable String ifNoneMatch,
      HttpServletResponse response) {

    String etag = jwtService.getJwksETag();
    response.setHeader(HttpHeaders.ETAG, etag);
    response.setHeader(HttpHeaders.CACHE_CONTROL, JWKS_CACHE_CONTROL);

    if (matchesIfNoneMatch(ifNoneMatch, etag)) {
      return ResponseEntity.status(HttpStatus.NOT_MODIFIED).build();
    }
    return ResponseEntity.ok()
        .header(HttpHeaders.ETAG, etag)
        .header(HttpHeaders.CACHE_CONTROL, JWKS_CACHE_CONTROL)
        .contentType(MediaType.APPLICATION_JSON)
        .body(jwtService.getJwksResponse());
  }

  /**
   * Evaluates an {@code If-None-Match} header against the strong ETag. Supports {@code *},
   * comma-separated entity-tags, and weak prefixes per RFC 9110 §13.1.2.
   */
  private static boolean matchesIfNoneMatch(@Nullable String ifNoneMatch, String etag) {
    if (ifNoneMatch == null || ifNoneMatch.isBlank()) {
      return false;
    }
    if (ifNoneMatch.trim().equals("*")) {
      return true;
    }
    return Arrays.stream(ifNoneMatch.split(","))
        .map(String::trim)
        .map(candidate -> candidate.startsWith("W/") ? candidate.substring(2) : candidate)
        .anyMatch(candidate -> candidate.equals(etag));
  }
}
