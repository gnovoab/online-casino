package com.gnovoab.virtualsports.football.sportsbook;

import static org.mockito.Mockito.mockStatic;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.boot.SpringApplication;

@SuppressWarnings("NullAway")
class SportsbookApplicationTest {

  @Test
  void mainDelegatesToSpringApplicationRun() {
    try (MockedStatic<SpringApplication> spring = mockStatic(SpringApplication.class)) {
      SportsbookApplication.main(new String[] {"--server.port=0"});
      spring.verify(() ->
          SpringApplication.run(SportsbookApplication.class, new String[] {"--server.port=0"}));
    }
  }
}
