package com.gnovoab.virtualsports.football.engine.odds;

import java.util.Random;

/** Test-only fixture proving the RngPort ArchUnit rule rejects direct randomness. */
public final class ForbiddenRandomFixture {

  int draw() {
    return new Random().nextInt(10);
  }
}
