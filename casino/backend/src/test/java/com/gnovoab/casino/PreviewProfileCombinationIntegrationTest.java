package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.shared.security.CorsProperties;
import com.gnovoab.casino.shared.security.JwtProperties;
import com.gnovoab.casino.shared.security.PreviewProperties;
import com.gnovoab.casino.shared.security.PreviewStartupValidator;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("Preview + dev profile combination fails closed during context startup (board #199)")
class PreviewProfileCombinationIntegrationTest {

  @ParameterizedTest
  @ValueSource(strings = {"dev,preview", "preview,dev"})
  @DisplayName("Spring context refresh fails closed for both dev/preview profile orders")
  void contextRefreshFailsClosedForBothProfileOrders(String profileList) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profileList.split(","));
    environment.setProperty("server.address", "127.0.0.1");
    environment.setProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1:55432/casino");
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context.setEnvironment(environment);
    context.registerBean(PreviewProperties.class, () -> new PreviewProperties(true, true));
    context.registerBean(
        CorsProperties.class,
        () -> new CorsProperties(List.of("http://127.0.0.1:14173"), false, true));
    context.registerBean(
        JwtProperties.class,
        () -> new JwtProperties("issuer", "casino-api", 900, 7, null, null, true, null));
    context.registerBean(PreviewStartupValidator.class);
    try {
      assertThatThrownBy(context::refresh)
          .hasRootCauseInstanceOf(IllegalStateException.class)
          .hasRootCauseMessage("preview profile cannot be combined with dev profile (fail closed)");
    } finally {
      context.close();
    }
  }
}
