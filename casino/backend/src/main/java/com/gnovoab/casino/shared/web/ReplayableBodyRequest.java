package com.gnovoab.casino.shared.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.SequenceInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Re-serves a body prefix already consumed by the rate-limit filter, followed by the untouched
 * remainder of the original stream, so downstream parsing sees the complete request body.
 */
final class ReplayableBodyRequest extends HttpServletRequestWrapper {

  private final byte[] prefix;

  ReplayableBodyRequest(HttpServletRequest request, byte[] prefix) {
    super(request);
    this.prefix = prefix;
  }

  @Override
  public ServletInputStream getInputStream() throws IOException {
    InputStream replay =
        new SequenceInputStream(new ByteArrayInputStream(prefix), super.getInputStream());
    return new ServletInputStream() {
      private boolean finished;

      @Override
      public int read() throws IOException {
        int b = replay.read();
        finished = b < 0;
        return b;
      }

      @Override
      public int read(byte[] buf, int off, int len) throws IOException {
        int n = replay.read(buf, off, len);
        finished = n < 0;
        return n;
      }

      @Override
      public boolean isFinished() {
        return finished;
      }

      @Override
      public boolean isReady() {
        return true;
      }

      @Override
      public void setReadListener(ReadListener readListener) {
        throw new UnsupportedOperationException("Async reads are not supported");
      }
    };
  }

  @Override
  public BufferedReader getReader() throws IOException {
    String encoding = getCharacterEncoding();
    Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
    return new BufferedReader(new InputStreamReader(getInputStream(), charset));
  }
}
