package com.gnovoab.virtualsports.football.sportsbook.shared;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Bounded HTTP response body reader: rejects oversized Content-Length before reading and never
 * buffers more than maxBytes from the response stream.
 */
public final class BoundedHttpBody {

  private BoundedHttpBody() {}

  public static final class BodyTooLargeException extends IOException {
    private static final long serialVersionUID = 1L;

    public BodyTooLargeException(String message) {
      super(message);
    }
  }

  public static byte[] readBytes(ClientHttpResponse response, int maxBytes) throws IOException {
    long contentLength = response.getHeaders().getContentLength();
    if (contentLength > maxBytes) {
      throw new BodyTooLargeException("response content-length exceeds bound");
    }
    InputStream body = response.getBody();
    if (body == null) {
      return new byte[0];
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int total = 0;
    int read;
    while ((read = body.read(buffer)) != -1) {
      if (total + read > maxBytes) {
        throw new BodyTooLargeException("response body exceeds bound");
      }
      out.write(buffer, 0, read);
      total += read;
    }
    return out.toByteArray();
  }

  public static String readUtf8(ClientHttpResponse response, int maxBytes) throws IOException {
    return new String(readBytes(response, maxBytes), StandardCharsets.UTF_8);
  }
}
