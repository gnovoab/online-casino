package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.shared.ProblemWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.json.JsonMapper;

/** Bounds POST /v1/bets request bodies before controller body resolution (16 KB contract cap). */
public class RequestBodyLimitFilter extends OncePerRequestFilter {

  public static final int MAX_BET_BODY_BYTES = 16384;

  private final JsonMapper jsonMapper;
  private final String problemTypeBaseUri;

  public RequestBodyLimitFilter(JsonMapper jsonMapper, String problemTypeBaseUri) {
    this.jsonMapper = jsonMapper;
    this.problemTypeBaseUri = problemTypeBaseUri;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().value();
    } catch (IllegalArgumentException ex) {
      reject(response, "Request path is invalid.");
      return;
    }
    if (!("POST".equals(request.getMethod()) && "/v1/bets".equals(path))) {
      filterChain.doFilter(request, response);
      return;
    }
    if (request.getContentLengthLong() > MAX_BET_BODY_BYTES) {
      reject(response, "Request body is too large.");
      return;
    }
    byte[] body = readBounded(request.getInputStream());
    if (body == null) {
      reject(response, "Request body is too large.");
      return;
    }
    filterChain.doFilter(new CachedBodyRequest(request, body), response);
  }

  private void reject(HttpServletResponse response, String detail) throws IOException {
    ProblemWriter.write(
        response,
        jsonMapper,
        problemTypeBaseUri,
        HttpStatus.BAD_REQUEST,
        "Validation Error",
        detail,
        "VALIDATION_ERROR");
  }

  private static byte @org.jspecify.annotations.Nullable [] readBounded(InputStream input)
      throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int total = 0;
    int read;
    while ((read = input.read(buffer)) != -1) {
      total += read;
      if (total > MAX_BET_BODY_BYTES) {
        return null;
      }
      out.write(buffer, 0, read);
    }
    return out.toByteArray();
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
          // Synchronous body is always ready.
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
      return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }

    @Override
    public int getContentLength() {
      return body.length;
    }

    @Override
    public long getContentLengthLong() {
      return body.length;
    }
  }
}
