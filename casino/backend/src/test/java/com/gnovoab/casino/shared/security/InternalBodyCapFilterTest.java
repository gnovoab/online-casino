package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("InternalBodyCapFilter Tests (TM-M1 8 KB body cap)")
class InternalBodyCapFilterTest {

  private final InternalBodyCapFilter filter = new InternalBodyCapFilter(8192);

  @Test
  @DisplayName("Body of exactly 8192 bytes passes and downstream can read the same payload")
  void bodyAtLimitPasses() throws Exception {
    String payload = "{\"x\":\"" + "a".repeat(8184) + "\"}";
    assertThat(payload.getBytes(StandardCharsets.UTF_8)).hasSize(8192);
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/x/wagers");
    request.setContent(payload.getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<String> seen = new AtomicReference<>();
    FilterChain chain =
        (req, res) ->
            seen.set(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8));

    filter.doFilter(request, response, chain);

    assertThat(seen.get()).isEqualTo(payload);
    assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
  }

  @Test
  @DisplayName("Body of 8193 bytes is rejected with 413 PAYLOAD_TOO_LARGE before deserialization")
  void bodyAboveLimitReturns413() throws Exception {
    byte[] oversized = ("{\"x\":\"" + "a".repeat(8185) + "\"}").getBytes(StandardCharsets.UTF_8);
    assertThat(oversized).hasSize(8193);
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/x/wagers");
    request.setContent(oversized);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString())
        .contains("\"status\":413")
        .contains("\"errorCode\":\"PAYLOAD_TOO_LARGE\"")
        .contains("8192");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Oversized Content-Length is rejected without reading the stream")
  void oversizedContentLengthRejected() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/x/wagers") {
          @Override
          public long getContentLengthLong() {
            return 8193L;
          }

          @Override
          public int getContentLength() {
            return 8193;
          }
        };
    request.addHeader(HttpHeaders.CONTENT_LENGTH, "8193");
    request.setContent(new byte[0]);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE.value());
    verify(chain, never()).doFilter(any(), any());
  }
}
