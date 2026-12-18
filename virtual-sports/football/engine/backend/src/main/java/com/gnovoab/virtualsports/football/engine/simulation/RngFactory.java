package com.gnovoab.virtualsports.football.engine.simulation;

/** Creates an {@link RngPort} for a persisted match seed. */
@FunctionalInterface
public interface RngFactory {

  RngPort create(long seed);
}
