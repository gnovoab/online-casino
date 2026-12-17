package com.gnovoab.casino.slot.math.config;

import java.util.Arrays;

/** One logical artifact path plus raw JSON bytes supplied by a catalog source. */
public final class MathArtifactResource {

  private final String path;
  private final byte[] bytes;

  public MathArtifactResource(String path, byte[] bytes) {
    this.path = path;
    this.bytes = Arrays.copyOf(bytes, bytes.length);
  }

  public String path() {
    return path;
  }

  public byte[] bytes() {
    return Arrays.copyOf(bytes, bytes.length);
  }
}
