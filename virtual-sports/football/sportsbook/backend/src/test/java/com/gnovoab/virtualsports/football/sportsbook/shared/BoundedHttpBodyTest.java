package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;

@SuppressWarnings("NullAway")
class BoundedHttpBodyTest {

  private ClientHttpResponse response(HttpHeaders headers, byte[] body) throws Exception {
    ClientHttpResponse response = mock(ClientHttpResponse.class);
    when(response.getHeaders()).thenReturn(headers);
    when(response.getBody()).thenReturn(new ByteArrayInputStream(body));
    return response;
  }

  @Test
  void rejectsOversizedContentLengthBeforeReading() throws Exception {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentLength(101);
    ClientHttpResponse response = response(headers, "short".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> BoundedHttpBody.readUtf8(response, 100))
        .isInstanceOf(BoundedHttpBody.BodyTooLargeException.class);
  }

  @Test
  void rejectsStreamExceedingCapAndAcceptsExactCap() throws Exception {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentLength(101);
    ClientHttpResponse oversized = response(headers, new byte[101]);
    assertThatThrownBy(() -> BoundedHttpBody.readBytes(oversized, 100))
        .isInstanceOf(BoundedHttpBody.BodyTooLargeException.class);

    HttpHeaders exactHeaders = new HttpHeaders();
    exactHeaders.setContentLength(100);
    ClientHttpResponse exact = response(exactHeaders, new byte[100]);
    assertThat(BoundedHttpBody.readBytes(exact, 100)).hasSize(100);
  }

  @Test
  void handlesUnknownLengthAndNullBody() throws Exception {
    ClientHttpResponse unknown =
        response(new HttpHeaders(), "hello".getBytes(StandardCharsets.UTF_8));
    assertThat(BoundedHttpBody.readUtf8(unknown, 10)).isEqualTo("hello");

    ClientHttpResponse empty = mock(ClientHttpResponse.class);
    when(empty.getHeaders()).thenReturn(new HttpHeaders());
    when(empty.getBody()).thenReturn(null);
    assertThat(BoundedHttpBody.readBytes(empty, 10)).isEmpty();
  }
}
