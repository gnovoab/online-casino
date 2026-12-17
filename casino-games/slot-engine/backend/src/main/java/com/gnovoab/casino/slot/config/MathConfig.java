package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.SecureRandomRngAdapter;
import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.MathArtifactSource;
import com.gnovoab.casino.slot.math.config.MathCatalog;
import com.gnovoab.casino.slot.math.config.MathCatalogLoader;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.math.kernel.PaylineSlotEvaluator;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(MathValidationProperties.class)
public class MathConfig {

  @Bean
  public RngPort rngPort() {
    return new SecureRandomRngAdapter();
  }

  @Bean
  @ConditionalOnMissingBean(MathArtifactSource.class)
  public MathArtifactSource mathArtifactSource(ApplicationContext applicationContext) {
    return new ClasspathMathArtifactSource(applicationContext);
  }

  @Bean
  public MathCatalog mathCatalog(
      MathArtifactSource artifactSource, MathValidationProperties validationProperties) {
    return MathCatalogLoader.load(artifactSource, validationProperties.toEffectiveLimits());
  }

  @Bean
  public GameCatalog gameCatalog(MathCatalog mathCatalog) {
    return mathCatalog.games();
  }

  @Bean
  public MathPackCatalog mathPackCatalog(MathCatalog mathCatalog) {
    return mathCatalog.packs();
  }

  @Bean
  public SlotEvaluator slotEvaluator() {
    return new PaylineSlotEvaluator();
  }
}
