package com.gnovoab.virtualsports.football.sportsbook.config;

import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Explicit JdbcClient bean (explicit SQL/FOR UPDATE locking without JPA entities). */
@Configuration
public class JdbcConfig {

  @Bean
  @ConditionalOnMissingBean(JdbcClient.class)
  public JdbcClient jdbcClient(DataSource dataSource) {
    return JdbcClient.create(dataSource);
  }
}
