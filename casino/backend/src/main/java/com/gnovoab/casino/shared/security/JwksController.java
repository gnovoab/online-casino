package com.gnovoab.casino.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class JwksController {

  private final JwtService jwtService;

  public JwksController(JwtService jwtService) {
    this.jwtService = jwtService;
  }

  @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<JwtService.JwksResponse> getJwks(
      HttpServletRequest request,
      HttpServletResponse response,
      @RequestHeader(name = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {

    String etag = jwtService.getJwksETag();

    // Conditional GET: return 304 if ETag matches
    if (ifNoneMatch != null && ifNoneMatch.equals(etag)) {
      response.setHeader(HttpHeaders.ETAG, etag);
      response.setHeader(
          HttpHeaders.CACHE_CONTROL, "public, max-age=300, stale-while-revalidate=60");
      return ResponseEntity.status(HttpStatus.NOT_MODIFIED).build();
    }

    // Set caching headers
    response.setHeader(HttpHeaders.ETAG, etag);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "public, max-age=300, stale-while-revalidate=60");

    return ResponseEntity.ok(jwtService.getJwksResponse());
  }
}
