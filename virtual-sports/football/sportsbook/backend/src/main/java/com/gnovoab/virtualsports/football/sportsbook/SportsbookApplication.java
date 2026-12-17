package com.gnovoab.virtualsports.football.sportsbook;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SportsbookApplication {

  public static void main(String[] args) {
    SpringApplication.run(SportsbookApplication.class, args);
  }
}
