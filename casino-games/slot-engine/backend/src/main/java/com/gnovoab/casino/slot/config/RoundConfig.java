package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import com.gnovoab.casino.slot.round.PlayerRateLimiter;
import com.gnovoab.casino.slot.round.RoundService;
import com.gnovoab.casino.slot.round.RoundSettings;
import com.gnovoab.casino.slot.round.persistence.GameRoundRepository;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.walletclient.UnconfiguredWalletPort;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@EnableConfigurationProperties({RoundProperties.class, RateLimitProperties.class})
public class RoundConfig {

  @Bean
  public PlayerRateLimiter playerRateLimiter(Clock clock, RateLimitProperties properties) {
    return new PlayerRateLimiter(clock, properties.validatedPerMinute());
  }

  @Bean
  public RoundSettings roundSettings(RoundProperties properties) {
    return properties.toSettings();
  }

  @Bean
  public RoundPersistence roundPersistence(
      GameRoundRepository repository,
      PlatformTransactionManager transactionManager,
      JdbcTemplate jdbcTemplate) {
    return new RoundPersistence(repository, transactionManager, jdbcTemplate);
  }

  @Bean
  public RoundSaga roundSaga(
      RoundPersistence roundPersistence,
      SlotEvaluator slotEvaluator,
      RngPort rngPort,
      Clock clock) {
    return new RoundSaga(roundPersistence, slotEvaluator, rngPort, clock);
  }

  @Bean
  @ConditionalOnMissingBean(WalletPort.class)
  public WalletPort walletPort() {
    return new UnconfiguredWalletPort();
  }

  @Bean
  public RoundService roundService(
      GameCatalog gameCatalog,
      MathPackCatalog mathPackCatalog,
      WalletPort walletPort,
      RoundPersistence roundPersistence,
      RoundSaga roundSaga,
      PlayerRateLimiter playerRateLimiter,
      Clock clock,
      SlotMetrics slotMetrics,
      RoundSettings roundSettings) {
    return new RoundService(
        gameCatalog,
        mathPackCatalog,
        walletPort,
        roundPersistence,
        roundSaga,
        playerRateLimiter,
        clock,
        slotMetrics,
        roundSettings);
  }
}
