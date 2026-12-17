package com.gnovoab.virtualsports.football.engine.simulation;

/**
 * Application-owned source of all outcome randomness. Production code uses the persisted match seed
 * through the seeded adapter; tests may provide scripted adapters. No outcome path may call random
 * APIs directly (ArchUnit-enforced).
 */
public interface RngPort {

  long nextLong();

  int nextInt(int originInclusive, int boundExclusive);

  double nextDouble();
}
