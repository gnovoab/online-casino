package com.gnovoab.virtualsports.football.sportsbook.config;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

@Configuration
public class FlywayConfig {

  @Bean(initMethod = "migrate")
  @ConditionalOnMissingBean(Flyway.class)
  public Flyway flyway(DataSource dataSource, Environment environment) {
    var configuration = Flyway.configure().locations("classpath:db/migration");
    String flywayUser = environment.getProperty("spring.flyway.user");
    String flywayPassword = environment.getProperty("spring.flyway.password");
    if (StringUtils.hasText(flywayUser)) {
      configuration.dataSource(
          jdbcUrl(dataSource), flywayUser, Objects.requireNonNullElse(flywayPassword, ""));
    } else {
      configuration.dataSource(dataSource);
    }
    return configuration.load();
  }

  private static String jdbcUrl(DataSource dataSource) {
    try (Connection connection = dataSource.getConnection()) {
      return connection.getMetaData().getURL();
    } catch (SQLException ex) {
      throw new IllegalStateException("Unable to determine JDBC URL for Flyway migration", ex);
    }
  }

  @Bean
  public static BeanFactoryPostProcessor entityManagerFactoryDependsOnFlyway() {
    return beanFactory -> {
      if (beanFactory.containsBeanDefinition("entityManagerFactory")) {
        BeanDefinition emf = beanFactory.getBeanDefinition("entityManagerFactory");
        emf.setDependsOn("flyway");
      }
    };
  }
}
