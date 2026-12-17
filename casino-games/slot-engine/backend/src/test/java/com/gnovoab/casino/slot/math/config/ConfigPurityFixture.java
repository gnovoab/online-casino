package com.gnovoab.casino.slot.math.config;

/** Test-only fixture proving math.config rejects Spring dependencies. */
public class ConfigPurityFixture {

  public Class<?> springType() {
    return org.springframework.context.ApplicationContext.class;
  }
}
