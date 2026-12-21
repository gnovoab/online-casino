package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayName("Effective rate-limit values per profile (board #282, ADR-008 section 4.4)")
class RateLimitProfileValuesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(PropertiesConfig.class);

  @EnableConfigurationProperties(RateLimitProperties.class)
  static class PropertiesConfig {}

  @Test
  @DisplayName("uat profile raises only per-IP refresh and logout to 60")
  void uatProfileValues() {
    runner
        .withPropertyValues("spring.profiles.active=uat")
        .run(
            context -> {
              RateLimitProperties limits = context.getBean(RateLimitProperties.class);
              assertThat(limits.refreshPerMinute()).isEqualTo(60);
              assertThat(limits.logoutPerMinute()).isEqualTo(60);
              assertThat(limits.loginPerMinute()).isEqualTo(5);
              assertThat(limits.registerPerMinute()).isEqualTo(5);
              assertThat(limits.loginPerAccountPerMinute()).isEqualTo(5);
              assertThat(limits.walletMutationPerPlayerPerMinute()).isEqualTo(30);
              assertThat(limits.selfExclusionPerPlayerPerMinute()).isEqualTo(5);
            });
  }

  @Test
  @DisplayName("default profile still yields 20 for refresh and logout")
  void defaultProfileValues() {
    runner.run(
        context -> {
          RateLimitProperties limits = context.getBean(RateLimitProperties.class);
          assertThat(limits.refreshPerMinute()).isEqualTo(20);
          assertThat(limits.logoutPerMinute()).isEqualTo(20);
          assertThat(limits.loginPerMinute()).isEqualTo(5);
          assertThat(limits.registerPerMinute()).isEqualTo(5);
          assertThat(limits.loginPerAccountPerMinute()).isEqualTo(5);
        });
  }
}
