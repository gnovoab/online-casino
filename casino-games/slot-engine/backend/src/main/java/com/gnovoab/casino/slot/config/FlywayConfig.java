package com.gnovoab.casino.slot.config;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Configuration
public class FlywayConfig {

  private static final String MIGRATION_LOCATION = "classpath:db/migration";

  @Bean(initMethod = "migrate")
  @ConditionalOnMissingBean(Flyway.class)
  @ConditionalOnProperty(
      prefix = "spring.flyway",
      name = "enabled",
      havingValue = "true",
      matchIfMissing = true)
  public Flyway flyway(Environment environment) {
    DriverManagerDataSource migrationDataSource =
        new DriverManagerDataSource(
            requireProperty(environment, "spring.datasource.url"),
            requireProperty(environment, "spring.flyway.user"),
            requireProperty(environment, "spring.flyway.password"));
    // *:future lets an older image start on a database a newer release already migrated (#278).
    // connectRetries rides out a database cold start: Flyway connects before the Hikari pool does.
    return Flyway.configure()
        .dataSource(migrationDataSource)
        .connectRetries(6)
        .locations(MIGRATION_LOCATION)
        .ignoreMigrationPatterns("*:future")
        .load();
  }

  private static String requireProperty(Environment environment, String key) {
    String value = environment.getProperty(key);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("Missing required property: " + key);
    }
    return value;
  }

  @Bean
  public static BeanFactoryPostProcessor entityManagerFactoryDependsOnFlyway() {
    return beanFactory -> {
      if (beanFactory.containsBeanDefinition("entityManagerFactory")
          && beanFactory.containsBeanDefinition("flyway")) {
        BeanDefinition emf = beanFactory.getBeanDefinition("entityManagerFactory");
        String[] existing = emf.getDependsOn();
        if (existing == null || existing.length == 0) {
          emf.setDependsOn("flyway");
        } else {
          String[] updated = new String[existing.length + 1];
          System.arraycopy(existing, 0, updated, 0, existing.length);
          updated[existing.length] = "flyway";
          emf.setDependsOn(updated);
        }
      }
    };
  }
}
