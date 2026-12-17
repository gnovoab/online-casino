package com.gnovoab.casino.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Pre-deserialization request body cap for internal wallet write endpoints (ADR-006 D6, TM-M1).
 * Rejects payloads above the configured byte limit with {@code 413 PAYLOAD_TOO_LARGE} before JSON
 * binding occurs. Not annotated with @Component; instantiated directly in SecurityConfig.
 */
public class InternalBodyCapFilter extends OncePerRequestFilter {

  private final int maxBodyBytes;

  public InternalBodyCapFilter(int maxBodyBytes) {
    this.maxBodyBytes = maxBodyBytes;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    long contentLength = request.getContentLengthLong();
    if (contentLength > maxBodyBytes) {
      writePayloadTooLarge(response);
      return;
    }
    byte[] body = request.getInputStream().readAllBytes();
    if (body.length > maxBodyBytes) {
      writePayloadTooLarge(response);
      return;
    }
    filterChain.doFilter(new CachedBodyRequest(request, body), response);
  }

  private void writePayloadTooLarge(HttpServletResponse response) throws IOException {
    response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response
        .getWriter()
        .write(
            "{\"type\":\"https://casino.gnovoab.com/errors/payload-too-large\","
                + "\"title\":\"Payload Too Large\","
                + "\"status\":413,"
                + "\"detail\":\"Request body exceeds maximum allowed size of "
                + maxBodyBytes
                + " bytes.\","
                + "\"errorCode\":\"PAYLOAD_TOO_LARGE\"}");
  }

  private static final class CachedBodyRequest extends HttpServletRequestWrapper {
    private final byte[] body;

    private CachedBodyRequest(HttpServletRequest request, byte[] body) {
      super(request);
      this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
      ByteArrayInputStream input = new ByteArrayInputStream(body);
      return new ServletInputStream() {
        @Override
        public boolean isFinished() {
          return input.available() == 0;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
          throw new UnsupportedOperationException("Async body reading is not supported");
        }

        @Override
        public int read() {
          return input.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
          return input.read(b, off, len);
        }
      };
    }

    @Override
    public BufferedReader getReader() {
      String encoding = getCharacterEncoding();
      Charset charset = encoding != null ? Charset.forName(encoding) : StandardCharsets.UTF_8;
      return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    @Override
    public int getContentLength() {
      return body.length;
    }

    @Override
    public long getContentLengthLong() {
      return Objects.requireNonNull(body).length;
    }
  }
}
