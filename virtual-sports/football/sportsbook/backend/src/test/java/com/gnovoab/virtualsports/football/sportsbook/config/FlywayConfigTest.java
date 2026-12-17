package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("Sportsbook FlywayConfig")
class FlywayConfigTest {

  @Test
  @DisplayName("is a no-op when no entityManagerFactory bean is present")
  void noOpWithoutEntityManagerFactory() {
    BeanFactoryPostProcessor postProcessor = FlywayConfig.entityManagerFactoryDependsOnFlyway();
    DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

    assertThatCode(() -> postProcessor.postProcessBeanFactory(beanFactory))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("makes entityManagerFactory depend on flyway when the bean exists")
  void entityManagerFactoryDependsOnFlywayWhenPresent() {
    BeanFactoryPostProcessor postProcessor = FlywayConfig.entityManagerFactoryDependsOnFlyway();
    DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
    beanFactory.registerBeanDefinition(
        "entityManagerFactory", new RootBeanDefinition(Object.class));

    postProcessor.postProcessBeanFactory(beanFactory);

    assertThat(beanFactory.getBeanDefinition("entityManagerFactory").getDependsOn())
        .containsExactly("flyway");
  }

  @Test
  @DisplayName("falls back to the application DataSource when spring.flyway.user is empty")
  void fallsBackToDataSourceWhenFlywayUserIsEmpty() throws Exception {
    DataSource dataSource = mock(DataSource.class);

    Flyway flyway = new FlywayConfig().flyway(dataSource, new MockEnvironment());

    assertThat(flyway.getConfiguration().getDataSource()).isNotNull();
    verify(dataSource, never()).getConnection();
  }

  @Test
  @DisplayName("uses explicit Flyway credentials when spring.flyway.user is set")
  void usesExplicitFlywayCredentialsWhenConfigured() throws Exception {
    DataSource dataSource = mock(DataSource.class);
    Connection connection = mock(Connection.class);
    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    when(dataSource.getConnection()).thenReturn(connection);
    when(connection.getMetaData()).thenReturn(metaData);
    when(metaData.getURL()).thenReturn("jdbc:postgresql://localhost:5433/football_sportsbook");
    MockEnvironment environment =
        new MockEnvironment()
            .withProperty("spring.flyway.user", "football_sportsbook_flyway")
            .withProperty("spring.flyway.password", "flyway-secret");

    Flyway flyway = new FlywayConfig().flyway(dataSource, environment);

    assertThat(flyway.getConfiguration().getUrl())
        .isEqualTo("jdbc:postgresql://localhost:5433/football_sportsbook");
    assertThat(flyway.getConfiguration().getUser()).isEqualTo("football_sportsbook_flyway");
    assertThat(flyway.getConfiguration().getPassword()).isEqualTo("flyway-secret");
  }
}
