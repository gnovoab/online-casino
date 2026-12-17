package com.gnovoab.casino.slot.math.kernel;

/** Test-only fixture proving the math.kernel purity ArchUnit rule rejects Jackson imports. */
public class KernelPurityFixture {

  public String tokenName() {
    return tools.jackson.core.JsonToken.START_OBJECT.asString();
  }
}
