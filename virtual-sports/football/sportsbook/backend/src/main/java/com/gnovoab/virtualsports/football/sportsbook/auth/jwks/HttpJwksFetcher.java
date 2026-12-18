package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import com.gnovoab.virtualsports.football.sportsbook.auth.JwtJson;
import com.gnovoab.virtualsports.football.sportsbook.config.AuthProperties;
import com.gnovoab.virtualsports.football.sportsbook.shared.BoundedHttpBody;
import com.gnovoab.virtualsports.football.sportsbook.shared.OutboundHttpSecurity;
import java.net.URI;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** HTTP adapter for the cached casino JWKS endpoint (max-age/ETag/304). */
public class HttpJwksFetcher implements JwksFetcher {

  private static final Pattern MAX_AGE = Pattern.compile("max-age=(\\d+)");
  private static final int MAX_JWKS_BYTES = 65536;

  private final RestClient restClient;
  private final URI jwksUri;
  private final JsonMapper strictMapper = JwtJson.strictMapper();

  public HttpJwksFetcher(RestClient restClient, URI jwksUri) {
    this.restClient = restClient;
    this.jwksUri = jwksUri;
  }

  public static HttpJwksFetcher create(AuthProperties properties) {
    return new HttpJwksFetcher(
        RestClient.builder()
            .requestFactory(
                OutboundHttpSecurity.noRedirectRequestFactory(
                    properties.connectTimeout(), properties.readTimeout()))
            .build(),
        properties.jwksUri());
  }

  @Override
  public Optional<FetchedJwks> fetch(@Nullable String etag) {
    try {
      return restClient
          .get()
          .uri(jwksUri)
          .headers(headers -> {
            headers.setAccept(
                java.util.List.of(org.springframework.http.MediaType.APPLICATION_JSON));
            if (etag != null && !etag.isBlank()) {
              headers.setIfNoneMatch(etag);
            }
          })
          .exchange((request, response) -> {
            HttpStatus status = HttpStatus.resolve(response.getStatusCode().value());
            if (status == HttpStatus.NOT_MODIFIED) {
              return Optional.of(FetchedJwks.notModifiedResponse());
            }
            if (status != HttpStatus.OK) {
              return Optional.<FetchedJwks>empty();
            }
            return parse(response);
          });
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  private Optional<FetchedJwks> parse(ClientHttpResponse response) {
    try {
      byte[] body = BoundedHttpBody.readBytes(response, MAX_JWKS_BYTES);
      JsonNode root = strictMapper.readTree(body);
      if (root == null || !root.isObject()) {
        return Optional.empty();
      }
      JsonNode keysNode = root.get("keys");
      if (keysNode == null || !keysNode.isArray()) {
        return Optional.empty();
      }
      Map<String, RSAPublicKey> keys = new HashMap<>();
      for (JsonNode jwk : keysNode) {
        JwkPublicKeyParser.ParsedJwk parsed = JwkPublicKeyParser.parse(jwk);
        if (parsed != null) {
          keys.put(parsed.kid(), parsed.key());
        }
      }
      if (keys.isEmpty()) {
        return Optional.empty();
      }
      String responseEtag = response.getHeaders().getFirst(HttpHeaders.ETAG);
      String cacheControl = response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL);
      return Optional.of(new FetchedJwks(keys, responseEtag, parseMaxAge(cacheControl), false));
    } catch (Exception ex) {
      return Optional.empty();
    }
  }

  static @Nullable Duration parseMaxAge(@Nullable String cacheControl) {
    if (cacheControl == null) {
      return null;
    }
    Matcher matcher = MAX_AGE.matcher(cacheControl);
    if (!matcher.find()) {
      return null;
    }
    try {
      long seconds = Long.parseLong(matcher.group(1));
      return seconds >= 0 ? Duration.ofSeconds(seconds) : null;
    } catch (NumberFormatException ex) {
      return null;
    }
  }
}
