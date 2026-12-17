package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

@DisplayName("FlywayConfig bean ordering")
class FlywayConfigTest {

  @Test
  @DisplayName("is a no-op when no entityManagerFactory bean is present")
  void noOpWithoutEntityManagerFactory() {
    BeanFactoryPostProcessor postProcessor = FlywayConfig.entityManagerFactoryDependsOnFlyway();
    DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

    assertThatCode(() -> postProcessor.postProcessBeanFactory(beanFactory))
        .doesNotThrowAnyException();
  }
}
