package com.gnovoab.virtualsports.football.engine;

import static org.mockito.Mockito.mockStatic;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.boot.SpringApplication;

@DisplayName("EngineApplication — Spring Boot entry point delegation")
class EngineApplicationTest {

  @Test
  @DisplayName("main delegates to SpringApplication.run with the application and arguments")
  void mainDelegatesToSpringApplication() {
    String[] args = {"--spring.profiles.active=test"};
    try (MockedStatic<SpringApplication> mocked = mockStatic(SpringApplication.class)) {
      EngineApplication.main(args);
      mocked.verify(() -> SpringApplication.run(EngineApplication.class, args));
    }
  }
}
