package com.gnovoab.casino.shared.config;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class FlywayConfig {

  @Bean(initMethod = "migrate")
  @ConditionalOnMissingBean(Flyway.class)
  public Flyway flyway(DataSource dataSource) {
    return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load();
  }

  @Bean
  public static BeanFactoryPostProcessor entityManagerFactoryDependsOnFlyway() {
    return beanFactory -> {
      if (beanFactory.containsBeanDefinition("entityManagerFactory")) {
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
