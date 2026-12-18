package com.gnovoab.casino.slot.auth;

import com.gnovoab.casino.slot.shared.TracePropagation;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Bounded-timeout JDK HTTP client for {@code GET /.well-known/jwks.json} with conditional ETag
 * requests and outbound trace/correlation propagation. Never throws; all failures become {@link
 * JwksFetchResult.Failure}.
 */
public final class HttpJwksFetcher implements JwksFetcher {

  private static final Pattern MAX_AGE =
      Pattern.compile("(?:^|,\\s*)max-age\\s*=\\s*\"?(\\d+)\"?", Pattern.CASE_INSENSITIVE);
  private static final int MAX_BODY_BYTES = 65_536;

  private final URI jwksUri;
  private final Duration readTimeout;
  private final TracePropagation tracePropagation;
  private final HttpClient httpClient;

  public HttpJwksFetcher(
      URI jwksUri,
      Duration connectTimeout,
      Duration readTimeout,
      TracePropagation tracePropagation) {
    this.jwksUri = jwksUri;
    this.readTimeout = readTimeout;
    this.tracePropagation = tracePropagation;
    this.httpClient =
        HttpClient.newBuilder()
            .connectTimeout(connectTimeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
  }

  @Override
  public JwksFetchResult fetch(@Nullable String etag) {
    try {
      HttpRequest.Builder builder =
          HttpRequest.newBuilder(jwksUri)
              .GET()
              .timeout(readTimeout)
              .header("Accept", "application/json");
      if (etag != null && !etag.isBlank()) {
        builder.header("If-None-Match", etag);
      }
      for (Map.Entry<String, String> header : tracePropagation.currentHeaders().entrySet()) {
        builder.header(header.getKey(), header.getValue());
      }
      HttpResponse<byte[]> response =
          httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
      int status = response.statusCode();
      if (status == 304) {
        return new JwksFetchResult.NotModified(
            response.headers().firstValue("ETag").orElse(etag),
            parseMaxAge(response.headers().firstValue("Cache-Control").orElse(null)));
      }
      if (status != 200) {
        return JwksFetchResult.Failure.INSTANCE;
      }
      byte[] body = response.body();
      if (body.length == 0 || body.length > MAX_BODY_BYTES) {
        return JwksFetchResult.Failure.INSTANCE;
      }
      Map<String, RSAPublicKey> keys = JwksDocument.parse(body);
      return new JwksFetchResult.Found(
          keys,
          response.headers().firstValue("ETag").orElse(null),
          parseMaxAge(response.headers().firstValue("Cache-Control").orElse(null)));
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return JwksFetchResult.Failure.INSTANCE;
    } catch (IOException | RuntimeException ex) {
      return JwksFetchResult.Failure.INSTANCE;
    }
  }

  static @Nullable Long parseMaxAge(@Nullable String cacheControl) {
    if (cacheControl == null || cacheControl.isBlank()) {
      return null;
    }
    Matcher matcher = MAX_AGE.matcher(cacheControl);
    if (!matcher.find()) {
      return null;
    }
    try {
      return Long.parseLong(matcher.group(1));
    } catch (NumberFormatException ex) {
      return null;
    }
  }
}
