package com.gnovoab.casino.slot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SlotEngineApplication {

  public static void main(String[] args) {
    SpringApplication.run(SlotEngineApplication.class, args);
  }
}
