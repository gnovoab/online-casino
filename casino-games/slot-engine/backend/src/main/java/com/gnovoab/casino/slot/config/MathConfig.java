package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.SecureRandomRngAdapter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MathConfig {

  @Bean
  public RngPort rngPort() {
    return new SecureRandomRngAdapter();
  }
}
